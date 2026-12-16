package com.vid2note.ai;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.common.exception.BizException;
import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.Cue;
import com.vid2note.asr.Transcript;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.pipeline.TaskContext;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Collectors;

/**
 * AI 助手语音输入（#8③，2026-12-08）：把前端录的短音频转成文字，填进输入框。
 *
 * <p>设计要点：
 * <ul>
 *   <li>**复用已有的 ASR 供应商卡**（设置 → 语音识别）：不新增配置项、不新增计费通道，
 *       用户在语音识别页配过的卡（火山/百炼/OpenAI 兼容/Groq…）直接可用；</li>
 *   <li>**内置本地 FunASR 不走这里**（它绑定流水线的长音频文件路径与任务上下文，
 *       为一段几秒的语音拉起本地引擎不划算）——本地卡时明确报错，引导用户配一张云卡；</li>
 *   <li>音频以 multipart 上传，落临时文件后交给既有 ASR 客户端，用完即删；</li>
 *   <li>只返回拼好的纯文本（取所有 cue 用空格连接），不返回时间轴——
 *       语音输入只需要文字，时间轴对输入框无意义。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/ai/voice")
public class AiVoiceController {

    private static final Logger log = LoggerFactory.getLogger(AiVoiceController.class);

    /** 单次语音输入上限（前端录音一般 5~60 秒，256kbps 下 90s≈2.8MB，留足余量） */
    private static final long MAX_BYTES = 8L * 1024 * 1024;

    private final ProviderService providerService;
    private final CloudAsrClient cloudAsrClient;
    private final VolcanoAsrClient volcanoAsrClient;
    private final BailianAsrClient bailianAsrClient;

    public AiVoiceController(ProviderService providerService,
                             CloudAsrClient cloudAsrClient,
                             VolcanoAsrClient volcanoAsrClient,
                             BailianAsrClient bailianAsrClient) {
        this.providerService = providerService;
        this.cloudAsrClient = cloudAsrClient;
        this.volcanoAsrClient = volcanoAsrClient;
        this.bailianAsrClient = bailianAsrClient;
    }

    /** 转写结果：text=拼好的文字（空字符串=识别不出内容，前端提示重录） */
    public record VoiceResult(String text, long latencyMs) {
    }

    @PostMapping("/transcribe")
    public Result<VoiceResult> transcribe(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam("file") MultipartFile file,
                                         @RequestParam(required = false) String lang) throws IOException {
        // lang 预留（部分 ASR 卡支持语言提示）；当前各客户端签名未透传，保留参数位不生效
        if (file == null || file.isEmpty()) {
            throw new BizException("音频为空");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BizException("录音过长（上限 8MB），请缩短后重试");
        }
        // 启用中的 ASR 卡（与流水线同口径：用户启用卡 → 平台卡回退）
        UserProvider p = providerService.active(user.id(), ProviderService.KIND_ASR);
        if (p == null) {
            throw new BizException("未配置语音识别供应商，请先在 设置 → 语音识别 里添加并启用一张云 ASR 卡");
        }
        if (ProviderService.PRESET_LOCAL.equals(p.getPreset())) {
            throw new BizException("当前启用的是「内置本地引擎」，它只用于长音频转写，不支持语音输入。"
                    + "请在 设置 → 语音识别 里启用一张云 ASR 卡（如火山豆包 / 百炼 / 硅基流动）。");
        }
        TaskContext.CloudAsr cfg = providerService.cloudAsrOf(p);
        if (cfg == null) {
            throw new BizException("语音识别供应商配置不完整");
        }

        long t0 = System.currentTimeMillis();
        // 原始扩展名跟随上传文件（webm/mp4/wav/m4a…）：云端接口按内容嗅探，扩展名只影响临时文件名
        String ext = extensionOf(file.getOriginalFilename());
        Path tmp = Files.createTempFile("ai_voice_", ext);
        try {
            Files.copy(file.getInputStream(), tmp, StandardCopyOption.REPLACE_EXISTING);
            Transcript tr = transcribeByCard(cfg, tmp);
            String text = tr == null || tr.cues() == null
                    ? ""
                    : tr.cues().stream()
                            .map(Cue::t)
                            .filter(t -> t != null && !t.isBlank())
                            .map(String::trim)
                            .collect(Collectors.joining(" "));
            long ms = System.currentTimeMillis() - t0;
            log.info("AI 语音输入转写完成: userId={}, preset={}, bytes={}, chars={}, {}ms",
                    user.id(), p.getPreset(), file.getSize(), text.length(), ms);
            return Result.ok(new VoiceResult(text, ms));
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException e) {
                log.debug("临时音频删除失败（可忽略）: {}", e.getMessage());
            }
        }
    }

    /** 按卡类型分流到既有 ASR 客户端（与 ProviderService.test / 流水线同一套客户端）。
     *  CloudAsr.engine 取值见 ProviderService.cloudAsrOf：volcano / bailian / cloud。
     *
     *  ★百炼必须走 BailianAsrClient：它的语音模型**不支持** OpenAI 的
     *  `POST /audio/transcriptions`（该路径在百炼上 404），要走原生
     *  multimodal-generation。这条已在 2026-12 的百炼 ASR 适配里踩过。
     */
    private Transcript transcribeByCard(TaskContext.CloudAsr cfg, Path audio) {
        if ("volcano".equals(cfg.engine())) {
            return volcanoAsrClient.transcribe(audio, cfg.apiKey(), cfg.baseUrl());
        }
        if ("bailian".equals(cfg.engine())) {
            return bailianAsrClient.transcribe(audio, cfg.baseUrl(), cfg.apiKey(), cfg.model(), null);
        }
        // cloud = 任意 OpenAI 兼容 /audio/transcriptions（OpenAI/Groq/硅基流动/自定义）
        return cloudAsrClient.transcribe(audio, cfg.baseUrl(), cfg.apiKey(), cfg.model());
    }

    private static String extensionOf(String name) {
        if (name == null) {
            return ".webm";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return ".webm";
        }
        String ext = name.substring(dot);
        // 只接受字母数字扩展名（防路径注入）
        return ext.matches("\\.[A-Za-z0-9]{1,5}") ? ext : ".webm";
    }
}