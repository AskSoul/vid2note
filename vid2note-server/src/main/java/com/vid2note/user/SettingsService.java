package com.vid2note.user;

import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.dto.AsrTestReq;
import com.vid2note.user.dto.LlmTestReq;
import com.vid2note.user.dto.SaveSettingsReq;
import com.vid2note.user.dto.SettingsVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 用户基础设置：行为开关（关闭深度思考/仅生成文稿）与平台 Cookie。
 * 保密（F2.1/F10.2）：AES-256-GCM 加密落库；读取只回状态位；日志不落敏感字段。
 * LLM/ASR 供应商配置见 ProviderService。
 */
@Service
public class SettingsService {

    private static final Logger log = LoggerFactory.getLogger(SettingsService.class);

    private final UserSettingMapper mapper;
    private final SecretCrypto crypto;
    private final LlmClient llmClient;
    private final CloudAsrClient cloudAsrClient;
    private final VolcanoAsrClient volcanoAsrClient;
    private final BailianAsrClient bailianAsrClient;
    /** Cookie 卡片元数据联动（2026-11-20 Cookie管理）：保存=刷新 savedAt、清除=删行 */
    private final CookieMetaService cookieMeta;

    public SettingsService(UserSettingMapper mapper, SecretCrypto crypto, LlmClient llmClient,
                           CloudAsrClient cloudAsrClient, VolcanoAsrClient volcanoAsrClient,
                           BailianAsrClient bailianAsrClient, CookieMetaService cookieMeta) {
        this.mapper = mapper;
        this.crypto = crypto;
        this.llmClient = llmClient;
        this.cloudAsrClient = cloudAsrClient;
        this.volcanoAsrClient = volcanoAsrClient;
        this.bailianAsrClient = bailianAsrClient;
        this.cookieMeta = cookieMeta;
    }

    public SettingsVO get(long userId) {
        UserSetting s = mapper.selectById(userId);
        if (s == null) {
            return new SettingsVO(false, false, false, false, false, false, false, false, "llm", false, false, null, null, null, false, null, false, true, false, false, false, "point",
                    true, true, "D:\\Videos", true, false, true, false, false, null, 10);
        }
        String provider = s.getDictProvider() == null || s.getDictProvider().isBlank() ? "llm" : s.getDictProvider();
        return new SettingsVO(s.getLlmNoThinking() != null && s.getLlmNoThinking() == 1,
                s.getBilibiliCookieEnc() != null,
                s.getDouyinCookieEnc() != null,
                s.getYoutubeCookieEnc() != null,
                s.getTwitterCookieEnc() != null,
                s.getInstagramCookieEnc() != null,
                s.getFacebookCookieEnc() != null,
                s.getNoSummary() != null && s.getNoSummary() == 1,
                provider,
                s.getDictYoudaoKey() != null && s.getDictYoudaoSecretEnc() != null,
                s.getDictBaiduAppid() != null && s.getDictBaiduSecretEnc() != null,
                s.getLearnNativeLang(),
                s.getLearnRepeatCount(),
                s.getLearnRepeatPauseSec(),
                s.getLearnPauseHidden() != null && s.getLearnPauseHidden() == 1,
                s.getLearnPronVoice(),
                s.getLearnListDualSub() != null && s.getLearnListDualSub() == 1,
                // 词块级高亮：NULL=默认开
                s.getLearnChunkHints() == null || s.getLearnChunkHints() == 1,
                // 整句 IPA：默认关
                s.getLearnSentIpa() != null && s.getLearnSentIpa() == 1,
                s.getRegenOldHintOff() != null && s.getRegenOldHintOff() == 1,
                s.getBilingualSubAuto() != null && s.getBilingualSubAuto() == 1,
                // 总结定位时间戳格式：空=单点（默认）
                s.getSummaryTsMode() == null || s.getSummaryTsMode().isBlank() ? "point" : s.getSummaryTsMode(),
                // 重新生成文稿清空收藏/笔记：默认开
                s.getRegenClearLearn() == null || s.getRegenClearLearn() == 1,
                s.getRegenClearPrompt() == null || s.getRegenClearPrompt() == 1,
                // 本地媒体库根目录：空=默认 D:\Videos
                s.getLocalMediaRoots() == null || s.getLocalMediaRoots().isBlank() ? "D:\\Videos" : s.getLocalMediaRoots(),
                // 双语字幕关联：NULL=默认开启
                s.getSubBilingualLink() == null || s.getSubBilingualLink() == 1,
                // 转写说话人分离：默认关（只影响之后转写/重生成文稿的任务）
                s.getSpeakerDiarization() != null && s.getSpeakerDiarization() == 1,
                // 词块标注生成开关：默认开（只影响之后生成/重新生成的任务）
                s.getChunkAnnotation() == null || s.getChunkAnnotation() == 1,
                // 文稿标点优先：默认关（开启后字幕无标点的任务改走语音识别）
                s.getPunctPreferAsr() != null && s.getPunctPreferAsr() == 1,
                // 词汇表展开自动发音：默认关（#12 2026-11-17）
                s.getLearnVocabAutoPron() != null && s.getLearnVocabAutoPron() == 1,
                // AI 助手人设（#65 L3）：空=默认口径
                s.getAiPersona(),
                // 关注回填条数（#47）：NULL/0=默认 10
                s.getFollowBackfill() == null || s.getFollowBackfill() <= 0 ? 10 : s.getFollowBackfill());
    }

    public void save(long userId, SaveSettingsReq req) {
        UserSetting s = mapper.selectById(userId);
        if (s == null) {
            s = new UserSetting();
            s.setUserId(userId);
            s.setNoSummary(0);
        }
        if (Boolean.TRUE.equals(req.clearBilibiliCookie())) {
            mapper.clearBilibiliCookie(userId);
            s.setBilibiliCookieEnc(null);
            cookieMeta.clearMeta(userId, com.vid2note.common.util.Platforms.BILIBILI);
        } else if (req.bilibiliCookie() != null && !req.bilibiliCookie().isBlank()) {
            s.setBilibiliCookieEnc(crypto.encrypt(req.bilibiliCookie().trim()));
            cookieMeta.markSaved(userId, com.vid2note.common.util.Platforms.BILIBILI);
        }
        if (Boolean.TRUE.equals(req.clearDouyinCookie())) {
            mapper.clearDouyinCookie(userId);
            s.setDouyinCookieEnc(null);
            cookieMeta.clearMeta(userId, com.vid2note.common.util.Platforms.DOUYIN);
        } else if (req.douyinCookie() != null && !req.douyinCookie().isBlank()) {
            s.setDouyinCookieEnc(crypto.encrypt(req.douyinCookie().trim()));
            cookieMeta.markSaved(userId, com.vid2note.common.util.Platforms.DOUYIN);
        }
        if (Boolean.TRUE.equals(req.clearYoutubeCookie())) {
            mapper.clearYoutubeCookie(userId);
            s.setYoutubeCookieEnc(null);
            cookieMeta.clearMeta(userId, com.vid2note.common.util.Platforms.YOUTUBE);
        } else if (req.youtubeCookie() != null && !req.youtubeCookie().isBlank()) {
            s.setYoutubeCookieEnc(crypto.encrypt(req.youtubeCookie().trim()));
            cookieMeta.markSaved(userId, com.vid2note.common.util.Platforms.YOUTUBE);
        }
        if (Boolean.TRUE.equals(req.clearTwitterCookie())) {
            mapper.clearTwitterCookie(userId);
            s.setTwitterCookieEnc(null);
            cookieMeta.clearMeta(userId, com.vid2note.common.util.Platforms.TWITTER);
        } else if (req.twitterCookie() != null && !req.twitterCookie().isBlank()) {
            s.setTwitterCookieEnc(crypto.encrypt(req.twitterCookie().trim()));
            cookieMeta.markSaved(userId, com.vid2note.common.util.Platforms.TWITTER);
        }
        if (Boolean.TRUE.equals(req.clearInstagramCookie())) {
            mapper.clearInstagramCookie(userId);
            s.setInstagramCookieEnc(null);
            cookieMeta.clearMeta(userId, com.vid2note.common.util.Platforms.INSTAGRAM);
        } else if (req.instagramCookie() != null && !req.instagramCookie().isBlank()) {
            s.setInstagramCookieEnc(crypto.encrypt(req.instagramCookie().trim()));
            cookieMeta.markSaved(userId, com.vid2note.common.util.Platforms.INSTAGRAM);
        }
        if (Boolean.TRUE.equals(req.clearFacebookCookie())) {
            mapper.clearFacebookCookie(userId);
            s.setFacebookCookieEnc(null);
            cookieMeta.clearMeta(userId, com.vid2note.common.util.Platforms.FACEBOOK);
        } else if (req.facebookCookie() != null && !req.facebookCookie().isBlank()) {
            s.setFacebookCookieEnc(crypto.encrypt(req.facebookCookie().trim()));
            cookieMeta.markSaved(userId, com.vid2note.common.util.Platforms.FACEBOOK);
        }
        if (req.noThinking() != null) {
            s.setLlmNoThinking(req.noThinking() ? 1 : 0);
        }
        if (req.noSummary() != null) {
            s.setNoSummary(req.noSummary() ? 1 : 0);
        }
        if (req.regenOldHintOff() != null) {
            s.setRegenOldHintOff(req.regenOldHintOff() ? 1 : 0);
        }
        if (req.bilingualSubAuto() != null) {
            s.setBilingualSubAuto(req.bilingualSubAuto() ? 1 : 0);
        }
        // 双语字幕关联（2026-10-26）：不传=保持原值
        if (req.subBilingualLink() != null) {
            s.setSubBilingualLink(req.subBilingualLink() ? 1 : 0);
        }
        // 转写说话人分离（2026-11-03）：不传=保持原值
        if (req.speakerDiarization() != null) {
            s.setSpeakerDiarization(req.speakerDiarization() ? 1 : 0);
        }
        // 词块标注生成开关（2026-11-17）：不传=保持原值
        if (req.chunkAnnotation() != null) {
            s.setChunkAnnotation(req.chunkAnnotation() ? 1 : 0);
        }
        // 文稿标点优先（2026-12-09）：不传=保持原值
        if (req.punctPreferAsr() != null) {
            s.setPunctPreferAsr(req.punctPreferAsr() ? 1 : 0);
        }
        // 总结定位时间戳格式：point=单点（默认）/ range=时间段；非法值归一为 point
        if (req.summaryTsMode() != null) {
            s.setSummaryTsMode("range".equalsIgnoreCase(req.summaryTsMode().trim()) ? "range" : "point");
        }
        if (req.regenClearLearn() != null) {
            s.setRegenClearLearn(req.regenClearLearn() ? 1 : 0);
        }
        if (req.regenClearPrompt() != null) {
            s.setRegenClearPrompt(req.regenClearPrompt() ? 1 : 0);
        }
        // 本地媒体库根目录：null=保持原值；非 null 逐行 trim 去空行，全空=恢复默认（置 null）
        if (req.localMediaRoots() != null) {
            String joined = java.util.Arrays.stream(req.localMediaRoots().split("\\r?\\n"))
                    .map(String::trim).filter(l -> !l.isEmpty())
                    .distinct()
                    .collect(java.util.stream.Collectors.joining("\n"));
            s.setLocalMediaRoots(joined.isEmpty() ? null : joined);
        }
        // 查词/翻译平台（语言学习模式）：provider 切换 + 有道/百度密钥保存（密钥留空=保持，clearYoudao/clearBaidu=清除）
        if (req.dictProvider() != null) {
            String p = req.dictProvider().trim().toLowerCase();
            s.setDictProvider("youdao".equals(p) || "baidu".equals(p) ? p : null);
        }
        if (Boolean.TRUE.equals(req.clearYoudao())) {
            mapper.clearYoudaoSecret(userId);
            s.setDictYoudaoSecretEnc(null);
        } else if (req.youdaoSecret() != null && !req.youdaoSecret().isBlank()) {
            s.setDictYoudaoSecretEnc(crypto.encrypt(req.youdaoSecret().trim()));
        }
        if (req.youdaoKey() != null) {
            s.setDictYoudaoKey(req.youdaoKey().trim().isEmpty() ? null : req.youdaoKey().trim());
        }
        if (Boolean.TRUE.equals(req.clearBaidu())) {
            mapper.clearBaiduSecret(userId);
            s.setDictBaiduSecretEnc(null);
        } else if (req.baiduSecret() != null && !req.baiduSecret().isBlank()) {
            s.setDictBaiduSecretEnc(crypto.encrypt(req.baiduSecret().trim()));
        }
        if (req.baiduAppId() != null) {
            s.setDictBaiduAppid(req.baiduAppId().trim().isEmpty() ? null : req.baiduAppId().trim());
        }
        // 学习模式设置（2026-10-12）：值域校验，非法值忽略（保持原值）
        if (req.learnNativeLang() != null) {
            String lang = req.learnNativeLang().trim().toLowerCase();
            s.setLearnNativeLang(java.util.List.of("zh", "en", "ja", "ko").contains(lang) ? lang : null);
        }
        if (req.learnRepeatCount() != null) {
            int n = req.learnRepeatCount();
            s.setLearnRepeatCount(n >= 0 && n <= 9 ? n : null);
        }
        if (req.learnRepeatPauseSec() != null) {
            double n = req.learnRepeatPauseSec();
            // 0-30 秒、0.1s 步进（非法值忽略=保持原值）
            s.setLearnRepeatPauseSec(n >= 0 && n <= 30 && Math.round(n * 10) == n * 10 ? n : null);
        }
        if (req.learnPauseHidden() != null) {
            s.setLearnPauseHidden(req.learnPauseHidden() ? 1 : 0);
        }
        if (req.learnPronVoice() != null) {
            String v = req.learnPronVoice().trim().toLowerCase();
            s.setLearnPronVoice(java.util.List.of("uk", "us", "off").contains(v) ? v : null);
        }
        if (req.learnListDualSub() != null) {
            s.setLearnListDualSub(req.learnListDualSub() ? 1 : 0);
        }
        if (req.learnChunkHints() != null) {
            s.setLearnChunkHints(req.learnChunkHints() ? 1 : 0);
        }
        if (req.learnSentIpa() != null) {
            s.setLearnSentIpa(req.learnSentIpa() ? 1 : 0);
        }
        if (req.learnVocabAutoPron() != null) {
            s.setLearnVocabAutoPron(req.learnVocabAutoPron() ? 1 : 0);
        }
        // 关注回填条数（#47）：null=保持原值；1~50 钳制（0 视为默认 10）
        if (req.followBackfill() != null) {
            int n = req.followBackfill();
            s.setFollowBackfill(n <= 0 ? 10 : Math.min(n, 50));
        }
        // AI 助手人设（#65 L3）：null=保持原值，空串=清空恢复默认口径，超长截断
        if (req.aiPersona() != null) {
            String persona = req.aiPersona().trim();
            s.setAiPersona(persona.isEmpty() ? null : (persona.length() > 2000 ? persona.substring(0, 2000) : persona));
        }
        s.setUpdatedAt(LocalDateTime.now());
        if (mapper.selectById(userId) == null) {
            mapper.insert(s);
        } else {
            // ai_persona 需允许清空（updateById 默认 NOT_NULL 策略会忽略 null 字段 → 清空不生效）
            // 用显式 set 覆盖该列；未传（null）时还原为库中原值，避免把既有值误清
            UserSetting db = mapper.selectById(userId);
            if (req.aiPersona() == null && db != null) {
                s.setAiPersona(db.getAiPersona());
            }
            mapper.updateById(s);
            if (req.aiPersona() != null) {
                mapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<UserSetting>()
                        .eq(UserSetting::getUserId, userId)
                        .set(UserSetting::getAiPersona, s.getAiPersona()));
            }
        }
        log.info("设置已保存: userId={}", userId);
    }

    /**
     * Cookie管理（2026-11-20）：扫码登录确认后按平台直接落库 Cookie（AES 加密，与设置页粘贴保存同一存位），
     * 供 CookieManageService 调用。
     */
    public void saveCookieText(long userId, String platform, String cookie) {
        if (cookie == null || cookie.isBlank()) {
            throw new BizException("Cookie 内容为空");
        }
        UserSetting s = mapper.selectById(userId);
        if (s == null) {
            s = new UserSetting();
            s.setUserId(userId);
            s.setNoSummary(0);
        }
        String text = cookie.trim();
        switch (platform) {
            case com.vid2note.common.util.Platforms.BILIBILI -> s.setBilibiliCookieEnc(crypto.encrypt(text));
            case com.vid2note.common.util.Platforms.DOUYIN -> s.setDouyinCookieEnc(crypto.encrypt(text));
            case com.vid2note.common.util.Platforms.YOUTUBE -> s.setYoutubeCookieEnc(crypto.encrypt(text));
            case com.vid2note.common.util.Platforms.TWITTER -> s.setTwitterCookieEnc(crypto.encrypt(text));
            case com.vid2note.common.util.Platforms.INSTAGRAM -> s.setInstagramCookieEnc(crypto.encrypt(text));
            case com.vid2note.common.util.Platforms.FACEBOOK -> s.setFacebookCookieEnc(crypto.encrypt(text));
            default -> throw new BizException("不支持的平台");
        }
        s.setUpdatedAt(LocalDateTime.now());
        if (mapper.selectById(userId) == null) {
            mapper.insert(s);
        } else {
            mapper.updateById(s);
        }
    }

    /** LLM 连通性测试（添加/编辑弹窗用临时值，不落库） */
    public LlmClient.LlmTestResult test(LlmTestReq req) {
        String baseUrl = req.baseUrl() == null ? null : req.baseUrl().trim();
        String model = req.model() == null ? null : req.model().trim();
        String apiKey = req.apiKey() == null || req.apiKey().isBlank() ? null : req.apiKey().trim();
        if (baseUrl == null || model == null) {
            throw new BizException("请填写 Base URL 和模型名");
        }
        return llmClient.test(baseUrl, apiKey, model);
    }

    /** ASR 连通性测试：engine=volcano 走豆包 WebSocket 探测；engine=bailian 走百炼原生接口真实转写探测；其余按 OpenAI 兼容 */
    public CloudAsrClient.TestResult testAsr(AsrTestReq req) {
        String engine = req.engine() == null ? "cloud" : req.engine().trim();
        String apiKey = req.apiKey() == null || req.apiKey().isBlank() ? null : req.apiKey().trim();
        String baseUrl = req.baseUrl() == null || req.baseUrl().isBlank() ? null : req.baseUrl().trim();
        if ("volcano".equals(engine)) {
            if (apiKey == null) {
                throw new BizException("请填写火山豆包的 API Key");
            }
            return volcanoAsrClient.test(apiKey, baseUrl);
        }
        if ("bailian".equals(engine)) {
            if (baseUrl == null) {
                throw new BizException("请填写百炼工作空间域名");
            }
            CloudAsrClient.TestResult br = bailianAsrClient.test(baseUrl, apiKey, req.model());
            return new CloudAsrClient.TestResult(br.ok(), br.latencyMs(), br.message());
        }
        if (baseUrl == null) {
            throw new BizException("请填写 Base URL");
        }
        return cloudAsrClient.test(baseUrl, apiKey);
    }

    // ---------- 供流水线读取 ----------

    public UserSetting loadSetting(long userId) {
        return mapper.selectById(userId);
    }

    public String decryptCookie(UserSetting s) {
        return s == null || s.getBilibiliCookieEnc() == null ? null : crypto.decrypt(s.getBilibiliCookieEnc());
    }

    public String decryptDouyinCookie(UserSetting s) {
        return s == null || s.getDouyinCookieEnc() == null ? null : crypto.decrypt(s.getDouyinCookieEnc());
    }

    public String decryptYoutubeCookie(UserSetting s) {
        return s == null || s.getYoutubeCookieEnc() == null ? null : crypto.decrypt(s.getYoutubeCookieEnc());
    }

    public String decryptTwitterCookie(UserSetting s) {
        return s == null || s.getTwitterCookieEnc() == null ? null : crypto.decrypt(s.getTwitterCookieEnc());
    }

    public String decryptInstagramCookie(UserSetting s) {
        return s == null || s.getInstagramCookieEnc() == null ? null : crypto.decrypt(s.getInstagramCookieEnc());
    }

    public String decryptFacebookCookie(UserSetting s) {
        return s == null || s.getFacebookCookieEnc() == null ? null : crypto.decrypt(s.getFacebookCookieEnc());
    }
}
