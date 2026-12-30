package com.vid2note.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.asr.VolcanoEndpoints;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.PortableCapabilities;
import com.vid2note.llm.LlmClient;
import com.vid2note.llm.LlmFlavor;
import com.vid2note.pipeline.TaskContext;
import com.vid2note.user.dto.ModelHealthVO;
import com.vid2note.user.dto.ProviderDetailVO;
import com.vid2note.user.dto.ProviderModelReq;
import com.vid2note.user.dto.ProviderModelVO;
import com.vid2note.user.dto.ProviderRolesVO;
import com.vid2note.user.dto.ProviderSettingsVO;
import com.vid2note.user.dto.ProviderTestResult;
import com.vid2note.user.dto.ProviderVO;
import com.vid2note.user.dto.RemoteModelsVO;
import com.vid2note.user.dto.SaveProviderReq;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 用户自配供应商（2026-12-21 参考 Mika 重构）：
 * - 供应商账号（名称/preset/Base URL/API Key/extra）存 user_provider；
 * - 一个供应商可添加多个模型（user_provider_model，kind=llm/asr）；
 * - 三个用途（大模型 llm / AI 助手 chat / 语音识别 asr）分别指向某个模型（user_provider_role）；
 *   chat 为空=跟随大模型，asr 为空=内置 FunASR 兜底。
 * 旧单模型接口（list/create/update/enable/delete/test）保持兼容：list 返回展开到模型层的 ProviderVO。
 */
@Service
public class ProviderService {

    private static final Logger log = LoggerFactory.getLogger(ProviderService.class);

    public static final String KIND_LLM = "llm";
    public static final String KIND_ASR = "asr";
    /** 对话专用卡旧类型（迁移后归入 llm 能力 + chat 用途） */
    public static final String KIND_CHAT = "chat";
    public static final String ROLE_LLM = "llm";
    public static final String ROLE_CHAT = "chat";
    public static final String ROLE_ASR = "asr";
    /** 平台卡（C 端素材库）：user_id=0 + scope=platform */
    public static final long PLATFORM_USER_ID = 0L;
    public static final String SCOPE_USER = "user";
    public static final String SCOPE_PLATFORM = "platform";
    public static final String PRESET_CUSTOM = "custom";
    public static final String PRESET_LOCAL = "local";
    /** 火山方舟+豆包语音合并预设（沿用历史 key）；PRESET_ARK=存量方舟卡 key（对外归一 volcano 兼容） */
    public static final String PRESET_VOLCANO = "volcano", PRESET_ARK = "ark";
    /** 百炼原生语音接口（qwen-audio-3.1-asr-flash，非 OpenAI Whisper 协议）；2026-12-21 起旧 key 与 qwen 同能力（大模型 + 语音识别） */
    public static final String PRESET_BAILIAN = "bailian";
    /** 通义千问 preset 也可挂百炼原生语音模型（baseUrl 自动剥 compatible-mode） */
    public static final String PRESET_QWEN = "qwen";
    private static final int MAX_PROVIDERS = 20;
    private static final int MAX_MODELS_PER_PROVIDER = 30;
    /** 允许挂语音识别模型的 preset（其余只允许大模型模型） */
    private static final Set<String> ASR_CAPABLE_PRESETS = Set.of(
            PRESET_LOCAL, PRESET_VOLCANO, PRESET_ARK, PRESET_BAILIAN, PRESET_QWEN, "openai", "openai_whisper",
            "siliconflow", "siliconflow_asr", "groq", PRESET_CUSTOM);
    /** 从服务商 /models 列表按模型名区分类型（供应商接口通常不返回能力字段） */
    private static final Pattern ASR_MODEL_NAME = Pattern.compile(
            "(?i)(whisper|sensevoice|funaudio|paraformer|(^|[-_/])asr([-_/]|$)|transcrib|transcription|"
                    + "speech[-_]?to[-_]?text|(^|[-_/])stt([-_/]|$)|qwen[-_]?audio|gpt-4o.*transcribe|"
                    + "seed[-_]?asr|doubao.*asr|nova-[23].*transcribe|deepgram|scribe)");
    private static final Pattern OTHER_MODEL_NAME = Pattern.compile(
            "(?i)(embed|rerank|moderation|(^|[-_/])tts([-_/]|$)|dall-e|imagen|(^|[-_/])veo|(^|[-_/])sora|"
                    + "video|realtime|audio-preview|speech[-_]?synthesis|text[-_]?to[-_]?speech|image[-_]?gen)");
    private static final Set<String> ASR_ONLY_PRESETS = Set.of(PRESET_LOCAL);
    private static final Set<String> LLM_ONLY_PRESETS = Set.of("deepseek", "zhipu", "kimi", "openrouter", "ollama");

    private final UserProviderMapper mapper;
    private final UserProviderModelMapper modelMapper;
    private final UserProviderRoleMapper roleMapper;
    private final SecretCrypto crypto;
    private final LlmClient llmClient;
    private final CloudAsrClient cloudAsrClient;
    private final VolcanoAsrClient volcanoAsrClient;
    private final BailianAsrClient bailianAsrClient;
    private final PortableCapabilities portable;
    private final ObjectMapper om;

    public ProviderService(UserProviderMapper mapper, UserProviderModelMapper modelMapper,
                           UserProviderRoleMapper roleMapper, SecretCrypto crypto, LlmClient llmClient,
                           CloudAsrClient cloudAsrClient, VolcanoAsrClient volcanoAsrClient,
                           BailianAsrClient bailianAsrClient, PortableCapabilities portable, ObjectMapper om) {
        this.mapper = mapper;
        this.modelMapper = modelMapper;
        this.roleMapper = roleMapper;
        this.crypto = crypto;
        this.llmClient = llmClient;
        this.cloudAsrClient = cloudAsrClient;
        this.volcanoAsrClient = volcanoAsrClient;
        this.bailianAsrClient = bailianAsrClient;
        this.portable = portable;
        this.om = om;
    }

    // ---------- 统一设置（新） ----------

    /** 统一供应商设置页：全部供应商 + 多模型 + 三个用途当前模型 */
    public ProviderSettingsVO settings(LoginUser user) {
        ensureLocalAsr(user.id());
        List<UserProvider> providers = mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, user.id())
                .orderByAsc(UserProvider::getSortOrder)
                .orderByAsc(UserProvider::getId));
        boolean hideLocal = portable.isPortable() && !portable.isLocalAsrInstalled();
        List<ProviderDetailVO> out = new ArrayList<>();
        Set<Long> hiddenLocalModelIds = new LinkedHashSet<>();
        for (UserProvider p : providers) {
            if (hideLocal && PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) {
                for (UserProviderModel m : modelsOf(p.getId())) hiddenLocalModelIds.add(m.getId());
                continue;
            }
            out.add(toDetail(p));
        }
        ProviderRolesVO roles = rolesOf(user.id());
        Long llm = roles.llm();
        Long chat = roles.chat();
        Long asr = roles.asr();
        if (asr != null && hiddenLocalModelIds.contains(asr)) asr = null;
        if (llm != null && hiddenLocalModelIds.contains(llm)) llm = null;
        if (chat != null && hiddenLocalModelIds.contains(chat)) chat = null;
        return new ProviderSettingsVO(out, new ProviderRolesVO(llm, chat, asr));
    }

    /** 新接口：创建供应商（可同时带多个模型） */
    @Transactional
    public ProviderDetailVO createProvider(LoginUser user, SaveProviderReq req) {
        UserProvider p = createInternal(user, req);
        VolcanoProviderSupport.validateAsr(p, modelsOf(p.getId()));
        return toDetail(p);
    }

    /** 新接口：更新供应商账号配置（名称/Base URL/API Key/extra） */
    @Transactional
    public ProviderDetailVO updateProvider(LoginUser user, long id, SaveProviderReq req) {
        UserProvider p = mustOwned(user, id);
        p.setName(checkedName(req.name(), p.getPreset()));
        applyConfig(p, req);
        validateProvider(p, modelsOf(p.getId()));
        VolcanoProviderSupport.validateAsr(p, modelsOf(p.getId()));
        p.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(p);
        return toDetail(p);
    }

    /** 新接口：供应商下添加模型 */
    @Transactional
    public ProviderModelVO addModel(LoginUser user, long providerId, ProviderModelReq req) {
        UserProvider p = mustOwned(user, providerId);
        String kind = normalizeKind(req.kind());
        if (PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) kind = KIND_ASR;
        checkPresetSupportsKind(p.getPreset(), kind);
        String model = normalizeModelName(req.model(), p.getPreset(), kind);
        long count = modelMapper.selectCount(new LambdaQueryWrapper<UserProviderModel>()
                .eq(UserProviderModel::getProviderId, providerId));
        if (count >= MAX_MODELS_PER_PROVIDER) {
            throw new BizException("单个供应商最多添加 " + MAX_MODELS_PER_PROVIDER + " 个模型");
        }
        if (model != null) {
            boolean dup = modelMapper.selectCount(new LambdaQueryWrapper<UserProviderModel>()
                    .eq(UserProviderModel::getProviderId, providerId)
                    .eq(UserProviderModel::getKind, kind)
                    .eq(UserProviderModel::getModel, model)) > 0;
            if (dup) throw new BizException("该供应商下已存在同名模型");
        }
        UserProviderModel m = new UserProviderModel();
        m.setUserId(p.getUserId());
        m.setProviderId(p.getId());
        m.setKind(kind);
        m.setModel(model);
        m.setSortOrder((int) count);
        m.setCreatedAt(LocalDateTime.now());
        m.setUpdatedAt(LocalDateTime.now());
        modelMapper.insert(m);
        VolcanoProviderSupport.validateAsr(p, modelsOf(p.getId()));
        // 该用途尚未选模型时自动选用新模型
        if (roleModelId(p.getUserId(), kind) == null) {
            upsertRole(p.getUserId(), kind, m.getId());
        }
        log.info("供应商模型已添加: userId={}, providerId={}, kind={}, model={}", p.getUserId(), p.getId(), kind, model);
        return toModelVO(m, p);
    }

    /** 新接口：修改模型名 */
    @Transactional
    public ProviderModelVO updateModel(LoginUser user, long modelId, ProviderModelReq req) {
        UserProviderModel m = mustOwnedModel(user, modelId);
        UserProvider p = mustOwned(user, m.getProviderId());
        String kind = req.kind() == null || req.kind().isBlank() ? m.getKind() : normalizeKind(req.kind());
        checkPresetSupportsKind(p.getPreset(), kind);
        String model = normalizeModelName(req.model(), p.getPreset(), kind);
        if (model != null) {
            boolean dup = modelMapper.selectCount(new LambdaQueryWrapper<UserProviderModel>()
                    .eq(UserProviderModel::getProviderId, p.getId())
                    .eq(UserProviderModel::getKind, kind)
                    .eq(UserProviderModel::getModel, model)
                    .ne(UserProviderModel::getId, modelId)) > 0;
            if (dup) throw new BizException("该供应商下已存在同名模型");
        }
        m.setKind(kind);
        m.setModel(model);
        m.setUpdatedAt(LocalDateTime.now());
        modelMapper.updateById(m);
        VolcanoProviderSupport.validateAsr(p, modelsOf(p.getId()));
        return toModelVO(m, p);
    }

    /** 新接口：删除模型（被用途使用的自动回退：llm→首个剩余大模型；chat→跟随大模型；asr→本地/首个剩余语音模型） */
    @Transactional
    public void deleteModel(LoginUser user, long modelId) {
        UserProviderModel m = mustOwnedModel(user, modelId);
        UserProvider p = mapper.selectById(m.getProviderId());
        if (p != null && PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) {
            throw new BizException("内置 FunASR 引擎不可删除");
        }
        modelMapper.deleteById(modelId);
        fallbackRolesAfterRemoved(m.getUserId(), List.of(modelId));
        log.info("供应商模型已删除: userId={}, modelId={}", m.getUserId(), modelId);
    }

    /** 新接口：删除供应商（连同其下全部模型；被用途使用的模型按规则回退） */
    @Transactional
    public void deleteProvider(LoginUser user, long id) {
        UserProvider p = mustOwned(user, id);
        if (PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) {
            throw new BizException("内置 FunASR 引擎不可删除");
        }
        List<UserProviderModel> models = modelsOf(id);
        List<Long> ids = models.stream().map(UserProviderModel::getId).toList();
        for (UserProviderModel m : models) modelMapper.deleteById(m.getId());
        mapper.deleteById(id);
        fallbackRolesAfterRemoved(p.getUserId(), ids);
        log.info("供应商已删除: userId={}, providerId={}, models={}", p.getUserId(), id, ids.size());
    }

    /** 新接口：设置用途使用的模型（role=llm/chat/asr；modelId=null 表示 chat 跟随大模型 / asr 本地兜底） */
    @Transactional
    public void setRole(LoginUser user, String role, Long modelId) {
        String r = normalizeRole(role);
        if (modelId != null) {
            UserProviderModel m = mustOwnedModel(user, modelId);
            String kind = m.getKind();
            if (ROLE_ASR.equals(r) && !KIND_ASR.equals(kind)) {
                throw new BizException("该模型不是语音模型，不能设为语音识别用途");
            }
            if (!ROLE_ASR.equals(r) && !KIND_LLM.equals(kind)) {
                throw new BizException("该模型不是大模型，不能设为该用途");
            }
        }
        upsertRole(user.id(), r, modelId);
        log.info("供应商用途已分配: userId={}, role={}, modelId={}", user.id(), r, modelId);
    }

    /**
     * 2026-12-21：模型列表入口解析——百炼工作空间域名/公网 dashscope 域名未带 /compatible-mode 时，
     * 直接拼 /models 会 404，需走 OpenAI 兼容入口 /compatible-mode/v1/models；
     * 返回候选 URL（兼容入口优先，404 时再回落 base+/models），已去重。
     */
    static List<String> remoteModelUrls(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        List<String> urls = new ArrayList<>();
        String lower = base.toLowerCase(Locale.ROOT);
        boolean aliyun = lower.contains("aliyuncs.com");
        boolean hasCompat = lower.contains("/compatible-mode");
        if (aliyun && !hasCompat) {
            String host = base;
            int cut = lower.indexOf("/api/v1");
            if (cut > 0) host = base.substring(0, cut);
            if (host.endsWith("/")) host = host.substring(0, host.length() - 1);
            urls.add(host + "/compatible-mode/v1/models");
            urls.add(base + "/models");
        } else {
            urls.add(base + "/models");
        }
        return new ArrayList<>(new LinkedHashSet<>(urls));
    }

    /** 火山方舟 Agent Plan 订阅接口地址（OpenAI 兼容 /api/plan/v3 或 Anthropic 兼容 /api/plan） */
    static boolean isArkAgentPlanUrl(String baseUrl) {
        String l = baseUrl == null ? "" : baseUrl.toLowerCase(Locale.ROOT);
        return l.contains("volces.com/api/plan") || l.contains("volcengineapi.com/api/plan");
    }

    /**
     * 火山方舟 Agent Plan 订阅接口不支持用订阅 Key 自动列模型：GET /api/plan/v3/models 返回
     * 401 AuthenticationError「Required authenticated query context is missing」（官方模型列表接口
     * ListArkAgentPlanModel 仅支持 AK/SK 管控面鉴权，订阅 API Key 不可用；chat/completions 正常）。
     * 这里按官方「支持模型及 Harness」文档给出常用模型兜底列表（2026-12-22 实测均可调用），仍可手动增删。
     */
    static final List<String> ARK_AGENT_PLAN_FALLBACK_MODELS = List.of(
            "ark-code-latest",
            "deepseek-v4.1-flash",
            "deepseek-v4.1-flash-1214",
            "deepseek-v4.1-flash-economy",
            "deepseek-v4-flash",
            "deepseek-v4-pro",
            "doubao-seed-2.0-mini",
            "doubao-seed-2.1-lite",
            "doubao-seed-2.1-pro",
            "doubao-seed-evolving",
            "glm-5.3-flash",
            "glm-5.4",
            "glm-5.3",
            "kimi-k2.8-preview",
            "kimi-k3.1-pro",
            "minimax-m4"
    );

    static RemoteModelsVO arkAgentPlanFallback(String preset) {
        List<String> all = new ArrayList<>(ARK_AGENT_PLAN_FALLBACK_MODELS);
        List<String> llm = new ArrayList<>();
        List<String> asr = new ArrayList<>();
        List<String> other = new ArrayList<>();
        classifyRemoteModels(preset, all, llm, asr, other);
        return new RemoteModelsVO(true, all, llm, asr, other,
                "Agent Plan 接口不支持自动获取模型列表，已按官方支持列表列出 " + all.size()
                        + " 个常用模型（可手动增删，或从方舟控制台复制模型名）");
    }

    /**
     * 2026-12-21：大模型调用用 Base URL 归一——百炼工作空间域名 / 公网 dashscope 域名用于大模型时
     * 需补 OpenAI 兼容前缀 `/compatible-mode/v1`（工作空间域名裸拼 /chat/completions 会 404，实测
     * `{host}/compatible-mode/v1/chat/completions` 200）；`/api/v1` 原生前缀自动剥掉；
     * 已带 `/compatible-mode` 或非阿里域名保持原样。ASR 仍用原始 Base URL（百炼原生客户端自己剥前缀）。
     */
    public static String llmBaseUrl(String baseUrl, String preset) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        if (base.isEmpty()) return base;
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String presetLow = preset == null ? "" : preset.trim().toLowerCase(Locale.ROOT);
        boolean aliyunPreset = PRESET_BAILIAN.equals(presetLow) || PRESET_QWEN.equals(presetLow);
        String lower = base.toLowerCase(Locale.ROOT);
        if (!aliyunPreset && !lower.contains("aliyuncs.com")) return base;
        if (lower.contains("/compatible-mode")) return base;
        int cut = lower.indexOf("/api/v1");
        if (cut > 0) base = base.substring(0, cut);
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/compatible-mode/v1";
    }

    /** 新接口：从服务商 /models 接口读取模型列表（获取失败返回 ok=false + 可读原因） */
    public RemoteModelsVO fetchRemoteModels(LoginUser user, long providerId) {
        UserProvider p = mustOwned(user, providerId);
        if (PRESET_LOCAL.equalsIgnoreCase(p.getPreset()) || isBlank(p.getBaseUrl())) {
            return new RemoteModelsVO(false, List.of(), List.of(), List.of(), List.of(), "该服务商不支持自动获取模型列表，请手动填写模型名");
        }
        List<String> urls = remoteModelUrls(p.getBaseUrl());
        try {
            String key = crypto.decrypt(p.getApiKeyEnc());
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(8))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            HttpResponse<String> resp = null;
            String usedUrl = urls.get(0);
            for (String candidate : urls) {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(candidate))
                        .timeout(Duration.ofSeconds(12))
                        .header("Accept", "application/json")
                        .GET();
                if (!isBlank(key)) b.header("Authorization", "Bearer " + key.trim());
                resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                usedUrl = candidate;
                // 仅 404 时尝试下一个候选入口（其它状态如 401/403/500 直接报错，避免掩盖鉴权问题）
                if (resp.statusCode() / 100 == 2 || resp.statusCode() != 404) break;
            }
            if (resp == null) {
                return new RemoteModelsVO(false, List.of(), List.of(), List.of(), List.of(), "该服务商不支持自动获取模型列表，请手动填写模型名");
            }
            if (resp.statusCode() / 100 != 2) {
                String body = resp.body() == null ? "" : resp.body().replaceAll("\\s+", " ").trim();
                if (body.length() > 180) body = body.substring(0, 180) + "…";
                // 2026-12-22：火山方舟 Agent Plan 订阅 Key 不支持 /models（401 Required authenticated query context is missing）
                // → 按官方支持列表兜底，避免用户只看到原始 401 无从下手（chat/completions 本身正常）
                if (isArkAgentPlanUrl(p.getBaseUrl()) && resp.statusCode() == 401
                        && body.toLowerCase(Locale.ROOT).contains("required authenticated query context")) {
                    log.info("Agent Plan 接口不支持自动列模型，使用官方支持列表兜底: providerId={}, url={}", providerId, usedUrl);
                    return arkAgentPlanFallback(p.getPreset());
                }
                log.warn("获取模型列表失败: providerId={}, url={}, status={}", providerId, usedUrl, resp.statusCode());
                return new RemoteModelsVO(false, List.of(), List.of(), List.of(), List.of(), "获取模型列表失败（HTTP " + resp.statusCode() + "）" + (body.isEmpty() ? "" : "：" + body));
            }
            JsonNode root = om.readTree(resp.body());
            JsonNode arr = root.isArray() ? root : root.path("data");
            if (!arr.isArray()) {
                return new RemoteModelsVO(false, List.of(), List.of(), List.of(), List.of(), "服务商返回格式不支持模型列表");
            }
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            for (JsonNode n : arr) {
                String id = n.isTextual() ? n.asText() : n.path("id").asText("");
                if (id != null && !id.isBlank()) ids.add(id.trim());
                if (ids.size() >= 500) break;
            }
            if (ids.isEmpty()) return new RemoteModelsVO(false, List.of(), List.of(), List.of(), List.of(), "服务商返回的模型列表为空，请手动填写模型名");
            List<String> all = new ArrayList<>(ids);
            List<String> llm = new ArrayList<>();
            List<String> asr = new ArrayList<>();
            List<String> other = new ArrayList<>();
            classifyRemoteModels(p.getPreset(), all, llm, asr, other);
            StringBuilder msg = new StringBuilder("已获取 ").append(all.size()).append(" 个模型：");
            msg.append("语言模型 ").append(llm.size()).append(" · 语音模型 ").append(asr.size());
            if (!other.isEmpty()) msg.append(" · 其他 ").append(other.size());
            return new RemoteModelsVO(true, all, llm, asr, other, msg.toString());
        } catch (Exception e) {
            return new RemoteModelsVO(false, List.of(), List.of(), List.of(), List.of(), "获取模型列表失败：" + rootMessage(e));
        }
    }

    // ---------- 查询（兼容旧接口） ----------

    public List<ProviderVO> list(LoginUser user, String kind, Boolean platform) {
        String k = checkKind(kind);
        if (Boolean.TRUE.equals(platform) && user.isStaff()) {
            return listFlattened(PLATFORM_USER_ID, k, false);
        }
        if (KIND_ASR.equals(k)) ensureLocalAsr(user.id());
        boolean hideLocal = KIND_ASR.equals(k) && portable.isPortable() && !portable.isLocalAsrInstalled();
        return listFlattened(user.id(), k, hideLocal);
    }

    private List<ProviderVO> listFlattened(long owner, String kind, boolean hideLocal) {
        List<UserProvider> providers = mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, owner)
                .orderByAsc(UserProvider::getSortOrder)
                .orderByAsc(UserProvider::getId));
        Long activeModel = roleModelId(owner, KIND_CHAT.equals(kind) ? ROLE_CHAT : kind);
        if (KIND_CHAT.equals(kind) && activeModel == null) {
            activeModel = roleModelId(owner, ROLE_LLM);
        }
        List<ProviderVO> out = new ArrayList<>();
        for (UserProvider p : providers) {
            if (hideLocal && PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) continue;
            for (UserProviderModel m : modelsOf(p.getId())) {
                String modelKind = m.getKind();
                boolean match = KIND_CHAT.equals(kind) ? KIND_LLM.equals(modelKind) : kind.equals(modelKind);
                if (!match) continue;
                out.add(toLegacyVO(m, p, activeModel != null && activeModel.equals(m.getId())));
            }
        }
        return out;
    }

    /** 流水线用：按用途取当前生效模型（合成为 UserProvider：id=模型 id，providerId=供应商 id） */
    public UserProvider active(long userId, String kind) {
        String role = KIND_CHAT.equals(kind) ? ROLE_CHAT : (KIND_ASR.equals(kind) ? ROLE_ASR : ROLE_LLM);
        Long modelId = roleModelId(userId, role);
        if (modelId == null && KIND_CHAT.equals(kind)) {
            return active(userId, KIND_LLM);
        }
        UserProvider p = resolveModel(userId, modelId);
        if (p == null && userId != PLATFORM_USER_ID) {
            // 回退平台卡（旧口径）
            Long platformModel = roleModelId(PLATFORM_USER_ID, role);
            if (platformModel == null && KIND_CHAT.equals(kind)) platformModel = roleModelId(PLATFORM_USER_ID, ROLE_LLM);
            p = resolveModel(PLATFORM_USER_ID, platformModel);
        }
        if (p != null && KIND_ASR.equals(kind) && PRESET_LOCAL.equals(p.getPreset())
                && portable.isPortable() && !portable.isLocalAsrInstalled()) {
            return null;
        }
        return p;
    }

    /** 按模型 id 解析本人可用的对话模型（AI 助手面板切换模型）；非 llm 模型或非本人返回 null */
    public UserProvider chatProviderById(long userId, Long providerId) {
        if (providerId == null || providerId <= 0) return null;
        UserProviderModel m = modelMapper.selectById(providerId);
        if (m == null || m.getUserId() == null || m.getUserId() != userId) return null;
        if (!KIND_LLM.equals(m.getKind())) return null;
        return synthesize(m, mapper.selectById(m.getProviderId()));
    }

    /** 本地 ASR 扩展包状态用：本地供应商 id / 是否正被语音识别用途使用 */
    public Long localProviderId(long userId) {
        UserProvider p = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getPreset, PRESET_LOCAL)
                .last("LIMIT 1"));
        return p == null ? null : p.getId();
    }

    public boolean isLocalAsrActive(long userId) {
        UserProvider p = active(userId, KIND_ASR);
        return p != null && PRESET_LOCAL.equalsIgnoreCase(p.getPreset());
    }

    // ---------- 旧 CRUD 兼容 ----------

    @Transactional
    public ProviderVO create(LoginUser user, SaveProviderReq req) {
        UserProvider p = createInternal(user, req);
        List<UserProviderModel> models = modelsOf(p.getId());
        VolcanoProviderSupport.validateAsr(p, models);
        UserProviderModel first = models.isEmpty() ? null : models.get(0);
        return first == null ? new ProviderVO(p.getId(), p.getKind(), p.getName(), p.getPreset(), p.getBaseUrl(),
                null, crypto.mask(p.getApiKeyEnc()), p.getExtra(), false)
                : toLegacyVO(first, p, false);
    }

    @Transactional
    public ProviderVO update(LoginUser user, long id, SaveProviderReq req) {
        updateProvider(user, id, req);
        UserProvider p = mustOwned(user, id);
        List<UserProviderModel> models = modelsOf(p.getId());
        UserProviderModel first = models.isEmpty() ? null : models.get(0);
        return first == null ? new ProviderVO(p.getId(), p.getKind(), p.getName(), p.getPreset(), p.getBaseUrl(),
                null, crypto.mask(p.getApiKeyEnc()), p.getExtra(), false)
                : toLegacyVO(first, p, false);
    }

    /** 旧「启用」：id 视为模型 id（旧列表返回的 id 即模型 id） */
    @Transactional
    public void enable(LoginUser user, long id) {
        UserProviderModel m = modelMapper.selectById(id);
        if (m == null) {
            // 兼容按供应商 id 传入：启用其首个模型
            UserProvider p = mustOwned(user, id);
            List<UserProviderModel> models = modelsOf(p.getId());
            if (models.isEmpty()) throw new BizException("该供应商还没有模型");
            m = models.get(0);
        } else {
            mustOwnedModel(user, id);
        }
        upsertRole(m.getUserId(), m.getKind(), m.getId());
        log.info("供应商模型已启用: userId={}, modelId={}, kind={}", m.getUserId(), m.getId(), m.getKind());
    }

    public void delete(LoginUser user, long id) {
        UserProviderModel m = modelMapper.selectById(id);
        if (m != null) deleteModel(user, id);
        else deleteProvider(user, id);
    }

    @Transactional
    public void reorder(LoginUser user, String kind, List<Long> ids) {
        if (ids == null) return;
        for (int i = 0; i < ids.size(); i++) {
            UserProvider p = mustOwned(user, ids.get(i));
            p.setSortOrder(i);
            p.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(p);
        }
    }

    public ProviderTestResult test(LoginUser user, long id) {
        return testModel(user, id);
    }

    public ProviderTestResult testModel(LoginUser user, long modelId) {
        UserProviderModel m = mustOwnedModel(user, modelId);
        UserProvider p = mustOwned(user, m.getProviderId());
        ProviderTestResult r = runModelTest(m, p);
        saveModelHealth(m, r.ok(), r.message());
        return r;
    }

    /** 实际请求上游测试模型连通性（不落库） */
    private ProviderTestResult runModelTest(UserProviderModel m, UserProvider p) {
        if (KIND_LLM.equals(m.getKind())) {
            LlmClient.LlmTestResult r = llmClient.test(llmBaseUrl(p.getBaseUrl(), p.getPreset()),
                    crypto.decrypt(p.getApiKeyEnc()), m.getModel());
            return new ProviderTestResult(r.ok(), r.latencyMs(), r.message());
        }
        if (PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) {
            return new ProviderTestResult(true, 0, "内置本地引擎，无需测试");
        }
        String engine = AsrEngineResolver.engineOf(p, m.getModel());
        CloudAsrClient.TestResult r;
        if ("volcano".equals(engine)) {
            r = volcanoAsrClient.test(decryptKey(p), VolcanoEndpoints.resolve(p.getBaseUrl()));
        } else if ("bailian".equals(engine)) {
            String model = isBlank(m.getModel()) ? BailianAsrClient.DEFAULT_MODEL : m.getModel().trim();
            CloudAsrClient.TestResult br = bailianAsrClient.test(p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()), model);
            return new ProviderTestResult(br.ok(), br.latencyMs(), br.message());
        } else {
            r = cloudAsrClient.test(p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()));
        }
        return new ProviderTestResult(r.ok(), r.latencyMs(), r.message());
    }

    /**
     * 自动可用性检测（2026-12-22 A+C）：force=false 时优先复用 10 分钟内缓存；
     * 配额耗尽且未到重置时间（healthRetryAt 未来）直接返回缓存失败，不再请求上游。
     */
    public ModelHealthVO checkModelHealth(LoginUser user, long modelId, boolean force) {
        UserProviderModel m = mustOwnedModel(user, modelId);
        long now = System.currentTimeMillis();
        if (!force && m.getHealthCheckedAt() != null && m.getHealthOk() != null) {
            Long checkedMs = ModelHealthPolicy.toMillis(m.getHealthCheckedAt());
            Long retryMs = ModelHealthPolicy.toMillis(m.getHealthRetryAt());
            boolean ok = m.getHealthOk() == 1;
            if (!ok && retryMs != null && retryMs > now) {
                return new ModelHealthVO(false, m.getHealthMsg(), checkedMs == null ? now : checkedMs, retryMs, true);
            }
            if (checkedMs != null && now - checkedMs < ModelHealthPolicy.CACHE_TTL_MS) {
                return new ModelHealthVO(ok, m.getHealthMsg(), checkedMs, retryMs, true);
            }
        }
        UserProvider p = mustOwned(user, m.getProviderId());
        ProviderTestResult r = runModelTest(m, p);
        saveModelHealth(m, r.ok(), r.message());
        Long checkedMsObj = ModelHealthPolicy.toMillis(m.getHealthCheckedAt());
        long checkedMs = checkedMsObj == null ? now : checkedMsObj;
        Long retryMs = ModelHealthPolicy.toMillis(m.getHealthRetryAt());
        return new ModelHealthVO(r.ok(), r.message(), checkedMs, retryMs, false);
    }

    /** 运行时对话结果写入模型健康状态（AiChatService 调用；不校验登录态） */
    public void recordHealth(long modelId, boolean ok, String msg) {
        try {
            UserProviderModel m = modelMapper.selectById(modelId);
            if (m == null) {
                return;
            }
            saveModelHealth(m, ok, msg);
        } catch (Exception e) {
            log.warn("记录模型健康状态失败（忽略）: modelId={}, err={}", modelId, e.getMessage());
        }
    }

    private void saveModelHealth(UserProviderModel m, boolean ok, String msg) {
        String text = msg == null ? null : (msg.length() > 500 ? msg.substring(0, 500) : msg);
        m.setHealthOk(ok ? 1 : 0);
        m.setHealthMsg(text);
        m.setHealthCheckedAt(LocalDateTime.now());
        m.setHealthRetryAt(ok ? null : ModelHealthPolicy.parseRetryAt(text));
        modelMapper.updateById(m);
    }

    // ---------- 流水线支撑 ----------

    /** 当前语音识别模型的云端转写配置；local 或未启用返回 null（走内置 FunASR） */
    public TaskContext.CloudAsr cloudAsrOf(UserProvider p) {
        if (p == null || PRESET_LOCAL.equalsIgnoreCase(p.getPreset())) return null;
        String engine = AsrEngineResolver.engineOf(p);
        if ("volcano".equals(engine)) {
            return new TaskContext.CloudAsr("volcano", VolcanoEndpoints.resolve(p.getBaseUrl()), decryptKey(p), null);
        }
        if ("bailian".equals(engine)) {
            String model = p.getModel() == null || p.getModel().isBlank()
                    ? BailianAsrClient.DEFAULT_MODEL : p.getModel().trim();
            return new TaskContext.CloudAsr("bailian", p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()), model);
        }
        return new TaskContext.CloudAsr("cloud", p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()), p.getModel());
    }

    public String decryptKey(UserProvider p) {
        return p == null ? null : crypto.decrypt(p.getApiKeyEnc());
    }

    /** 便携版安装本地 ASR 扩展后调用：确保 local 供应商/模型存在并设为语音识别用途 */
    @Transactional
    public void activateLocalAsr(long userId) {
        ensureLocalAsr(userId);
        UserProvider local = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getPreset, PRESET_LOCAL)
                .last("LIMIT 1"));
        if (local != null) {
            List<UserProviderModel> models = modelsOf(local.getId());
            if (!models.isEmpty()) upsertRole(userId, ROLE_ASR, models.get(0).getId());
        }
        log.info("本地语音识别已启用: userId={}", userId);
    }

    /** 便携版卸载本地 ASR 扩展时调用：删除本地供应商/模型；原语音识别用途回退首个云端 ASR 或空 */
    @Transactional
    public void removeLocalAsr(long userId) {
        List<UserProvider> locals = mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getPreset, PRESET_LOCAL));
        List<Long> removed = new ArrayList<>();
        for (UserProvider p : locals) {
            for (UserProviderModel m : modelsOf(p.getId())) {
                removed.add(m.getId());
                modelMapper.deleteById(m.getId());
            }
            mapper.deleteById(p.getId());
        }
        if (!removed.isEmpty()) fallbackRolesAfterRemoved(userId, removed);
        log.info("本地语音识别已移除: userId={}, models={}", userId, removed.size());
    }

    // ---------- 内部 ----------

    private UserProvider createInternal(LoginUser user, SaveProviderReq req) {
        String preset = normalizePreset(req.preset());
        boolean platformCard = Boolean.TRUE.equals(req.platform()) && user.isStaff();
        long owner = platformCard ? PLATFORM_USER_ID : user.id();
        long count = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, owner));
        if (count >= MAX_PROVIDERS) throw new BizException("最多添加 " + MAX_PROVIDERS + " 个供应商");
        if (PRESET_LOCAL.equals(preset)) {
            if (portable.isPortable() && !portable.isLocalAsrInstalled()) {
                throw new BizException("本地语音识别扩展包尚未安装，请在设置→供应商下载安装");
            }
            boolean exists = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                    .eq(UserProvider::getUserId, owner)
                    .eq(UserProvider::getPreset, PRESET_LOCAL)) > 0;
            if (exists) throw new BizException("内置 FunASR 引擎已存在，无需重复添加");
        }
        List<ProviderModelReq> reqModels = new ArrayList<>();
        if (req.models() != null && !req.models().isEmpty()) {
            reqModels.addAll(req.models());
        } else {
            String kind;
            if (PRESET_LOCAL.equals(preset)) kind = KIND_ASR;
            else if (req.kind() == null || req.kind().isBlank()) kind = KIND_LLM;
            else kind = normalizeKind(req.kind());
            reqModels.add(new ProviderModelReq(kind, req.model()));
        }
        List<UserProviderModel> toInsert = new ArrayList<>();
        for (ProviderModelReq rm : reqModels) {
            String kind = normalizeKind(rm.kind());
            if (PRESET_LOCAL.equals(preset)) kind = KIND_ASR;
            checkPresetSupportsKind(preset, kind);
            String model = normalizeModelName(rm.model(), preset, kind);
            UserProviderModel m = new UserProviderModel();
            m.setUserId(owner);
            m.setKind(kind);
            m.setModel(model);
            toInsert.add(m);
        }
        if (toInsert.isEmpty()) throw new BizException("请至少添加一个模型");
        boolean hasLlm = toInsert.stream().anyMatch(m -> KIND_LLM.equals(m.getKind()));
        UserProvider p = new UserProvider();
        p.setUserId(owner);
        p.setScope(platformCard ? SCOPE_PLATFORM : SCOPE_USER);
        p.setKind(hasLlm ? KIND_LLM : KIND_ASR);
        p.setPreset(preset);
        p.setName(checkedName(req.name(), preset));
        applyConfig(p, req);
        validateProvider(p, toInsert);
        p.setEnabled(0);
        p.setSortOrder((int) count);
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        mapper.insert(p);
        int idx = 0;
        List<UserProviderModel> inserted = new ArrayList<>();
        for (UserProviderModel m : toInsert) {
            m.setProviderId(p.getId());
            m.setSortOrder(idx++);
            m.setCreatedAt(LocalDateTime.now());
            m.setUpdatedAt(LocalDateTime.now());
            modelMapper.insert(m);
            inserted.add(m);
        }
        // 用途未选择时自动选首个对应模型（沿用旧「添加即启用首张卡」体验）
        Long llmModel = inserted.stream().filter(m -> KIND_LLM.equals(m.getKind())).map(UserProviderModel::getId).findFirst().orElse(null);
        Long asrModel = inserted.stream().filter(m -> KIND_ASR.equals(m.getKind())).map(UserProviderModel::getId).findFirst().orElse(null);
        if (llmModel != null && roleModelId(owner, ROLE_LLM) == null) upsertRole(owner, ROLE_LLM, llmModel);
        if (asrModel != null && roleModelId(owner, ROLE_ASR) == null) upsertRole(owner, ROLE_ASR, asrModel);
        log.info("供应商已添加: userId={}, scope={}, providerId={}, name={}, preset={}, models={}",
                owner, p.getScope(), p.getId(), p.getName(), preset, inserted.size());
        return p;
    }

    private void applyConfig(UserProvider p, SaveProviderReq req) {
        if (req.baseUrl() != null) p.setBaseUrl(req.baseUrl().isBlank() ? null : req.baseUrl().trim());
        if (req.apiKey() != null && !req.apiKey().isBlank()) p.setApiKeyEnc(crypto.encrypt(req.apiKey().trim()));
        if (req.extra() != null) p.setExtra(req.extra().isBlank() ? null : req.extra().trim());
    }

    private void validateProvider(UserProvider p, List<UserProviderModel> models) {
        if (isBlank(p.getName())) throw new BizException("请填写供应商名称");
        String preset = p.getPreset() == null ? "" : p.getPreset().trim().toLowerCase();
        if (PRESET_LOCAL.equals(preset)) return;
        boolean hasLlm = models.stream().anyMatch(m -> KIND_LLM.equals(m.getKind()));
        boolean hasAsr = models.stream().anyMatch(m -> KIND_ASR.equals(m.getKind()));
        if (hasLlm) {
            if (isBlank(p.getBaseUrl())) throw new BizException("请填写 Base URL");
            for (UserProviderModel m : models) {
                if (KIND_LLM.equals(m.getKind()) && isBlank(m.getModel())) throw new BizException("请填写模型名");
            }
        }
        if (hasAsr) {
            if (PRESET_VOLCANO.equals(preset)) {
                if (p.getApiKeyEnc() == null) throw new BizException("请填写火山豆包的 API Key");
            } else if (PRESET_BAILIAN.equals(preset) || PRESET_QWEN.equals(preset)) {
                if (isBlank(p.getBaseUrl())) throw new BizException("请填写百炼工作空间域名（如 https://llm-xxxx.cn-beijing.maas.aliyuncs.com）");
                if (p.getApiKeyEnc() == null) throw new BizException("请填写百炼 API Key");
            } else {
                if (isBlank(p.getBaseUrl())) throw new BizException("请填写 Base URL");
                for (UserProviderModel m : models) {
                    if (KIND_ASR.equals(m.getKind()) && isBlank(m.getModel())) throw new BizException("请填写模型名");
                }
            }
        }
    }

    private void checkPresetSupportsKind(String preset, String kind) {
        String p = preset == null ? PRESET_CUSTOM : preset.trim().toLowerCase();
        if (KIND_ASR.equals(kind)) {
            if (!ASR_CAPABLE_PRESETS.contains(p)) throw new BizException("该供应商预设不支持添加语音模型");
        } else if (KIND_LLM.equals(kind)) {
            if (PRESET_LOCAL.equals(p)) {
                throw new BizException("该供应商预设不支持添加语言模型");
            }
        }
    }

    private String normalizeModelName(String raw, String preset, String kind) {
        String model = raw == null ? "" : raw.trim();
        if (model.isEmpty()) {
            if (PRESET_LOCAL.equalsIgnoreCase(preset) && KIND_ASR.equals(kind)) return "FunASR";
            if ((PRESET_VOLCANO.equalsIgnoreCase(preset) || PRESET_ARK.equalsIgnoreCase(preset)) && KIND_ASR.equals(kind)) return "豆包语音识别";
            if (KIND_ASR.equals(kind) && (PRESET_BAILIAN.equalsIgnoreCase(preset) || PRESET_QWEN.equalsIgnoreCase(preset))) return null;
            throw new BizException("请填写模型名");
        }
        if (model.length() > 128) throw new BizException("模型名过长（≤128 字）");
        return model;
    }

    private ProviderDetailVO toDetail(UserProvider p) {
        List<ProviderModelVO> models = modelsOf(p.getId()).stream().map(m -> toModelVO(m, p)).toList();
        return new ProviderDetailVO(p.getId(), p.getKind(), p.getName(), VolcanoProviderSupport.publicPreset(p.getPreset()), p.getBaseUrl(),
                crypto.mask(p.getApiKeyEnc()), p.getExtra(), models);
    }

    private ProviderModelVO toModelVO(UserProviderModel m, UserProvider p) {
        LlmFlavor flavor = p == null ? null : LlmFlavor.of(p.getBaseUrl());
        boolean llm = KIND_LLM.equals(m.getKind());
        boolean vision = llm && flavor != null && flavor.visionSupported(m.getModel());
        boolean web = llm && flavor != null && flavor.webSearchSupported(m.getModel());
        Boolean healthOk = m.getHealthOk() == null ? null : m.getHealthOk() == 1;
        return new ProviderModelVO(m.getId(), m.getProviderId(), m.getKind(), m.getModel(), vision, web,
                healthOk, m.getHealthMsg(), ModelHealthPolicy.toMillis(m.getHealthCheckedAt()),
                ModelHealthPolicy.toMillis(m.getHealthRetryAt()));
    }

    private ProviderVO toLegacyVO(UserProviderModel m, UserProvider p, boolean enabled) {
        return new ProviderVO(m.getId(), m.getKind(), p.getName(), VolcanoProviderSupport.publicPreset(p.getPreset()), p.getBaseUrl(),
                m.getModel(), crypto.mask(p.getApiKeyEnc()), p.getExtra(), enabled);
    }

    private List<UserProviderModel> modelsOf(long providerId) {
        return modelMapper.selectList(new LambdaQueryWrapper<UserProviderModel>()
                .eq(UserProviderModel::getProviderId, providerId)
                .orderByAsc(UserProviderModel::getSortOrder)
                .orderByAsc(UserProviderModel::getId));
    }

    private ProviderRolesVO rolesOf(long userId) {
        return new ProviderRolesVO(roleModelId(userId, ROLE_LLM),
                roleModelId(userId, ROLE_CHAT), roleModelId(userId, ROLE_ASR));
    }

    private Long roleModelId(long userId, String role) {
        UserProviderRole r = roleMapper.selectOne(new LambdaQueryWrapper<UserProviderRole>()
                .eq(UserProviderRole::getUserId, userId)
                .eq(UserProviderRole::getRole, role)
                .last("LIMIT 1"));
        return r == null ? null : r.getModelId();
    }

    private void upsertRole(long userId, String role, Long modelId) {
        UserProviderRole r = roleMapper.selectOne(new LambdaQueryWrapper<UserProviderRole>()
                .eq(UserProviderRole::getUserId, userId)
                .eq(UserProviderRole::getRole, role)
                .last("LIMIT 1"));
        LocalDateTime now = LocalDateTime.now();
        if (r == null) {
            r = new UserProviderRole();
            r.setUserId(userId);
            r.setRole(role);
            r.setModelId(modelId);
            r.setUpdatedAt(now);
            roleMapper.insert(r);
        } else {
            r.setModelId(modelId);
            r.setUpdatedAt(now);
            roleMapper.updateById(r);
        }
    }

    /** 删除模型/供应商后修复指向被删模型的用途：llm→首个剩余大模型；chat→跟随大模型；asr→本地或首个剩余语音模型 */
    private void fallbackRolesAfterRemoved(long owner, List<Long> removedModelIds) {
        if (removedModelIds.isEmpty()) return;
        List<UserProviderRole> roles = roleMapper.selectList(new LambdaQueryWrapper<UserProviderRole>()
                .eq(UserProviderRole::getUserId, owner));
        for (UserProviderRole r : roles) {
            if (r.getModelId() == null || !removedModelIds.contains(r.getModelId())) continue;
            Long next = null;
            if (ROLE_CHAT.equals(r.getRole())) {
                next = null; // 跟随大模型
            } else if (ROLE_LLM.equals(r.getRole())) {
                next = firstRemainingModel(owner, KIND_LLM);
            } else if (ROLE_ASR.equals(r.getRole())) {
                Long local = localModelId(owner);
                next = local != null ? local : firstRemainingModel(owner, KIND_ASR);
            }
            r.setModelId(next);
            r.setUpdatedAt(LocalDateTime.now());
            roleMapper.updateById(r);
        }
    }

    private Long localModelId(long owner) {
        UserProvider local = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, owner)
                .eq(UserProvider::getPreset, PRESET_LOCAL)
                .last("LIMIT 1"));
        if (local == null) return null;
        List<UserProviderModel> ms = modelsOf(local.getId());
        return ms.isEmpty() ? null : ms.get(0).getId();
    }

    private Long firstRemainingModel(long owner, String kind) {
        List<UserProvider> providers = mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, owner)
                .orderByAsc(UserProvider::getSortOrder)
                .orderByAsc(UserProvider::getId));
        for (UserProvider p : providers) {
            for (UserProviderModel m : modelsOf(p.getId())) {
                if (kind.equals(m.getKind())) return m.getId();
            }
        }
        return null;
    }

    private UserProvider resolveModel(long owner, Long modelId) {
        if (modelId == null) return null;
        UserProviderModel m = modelMapper.selectById(modelId);
        if (m == null || m.getUserId() == null || m.getUserId() != owner) return null;
        return synthesize(m, mapper.selectById(m.getProviderId()));
    }

    private UserProvider synthesize(UserProviderModel m, UserProvider p) {
        if (p == null) return null;
        UserProvider out = new UserProvider();
        out.setId(m.getId());
        out.setProviderId(p.getId());
        out.setUserId(p.getUserId());
        out.setScope(p.getScope());
        out.setKind(m.getKind());
        out.setName(p.getName());
        out.setPreset(p.getPreset());
        // 大模型走 OpenAI 兼容入口（百炼工作空间/公网域名自动补 /compatible-mode/v1）；语音识别保持原始域名
        out.setBaseUrl(KIND_LLM.equals(m.getKind()) ? llmBaseUrl(p.getBaseUrl(), p.getPreset()) : p.getBaseUrl());
        out.setModel(m.getModel());
        out.setApiKeyEnc(p.getApiKeyEnc());
        out.setExtra(p.getExtra());
        out.setEnabled(1);
        out.setSortOrder(p.getSortOrder());
        out.setCreatedAt(p.getCreatedAt());
        out.setUpdatedAt(p.getUpdatedAt());
        return out;
    }

    /** ASR 无本地供应商时重建内置 FunASR 兜底（provider + model + role asr 未分配时指向它） */
    private void ensureLocalAsr(long userId) {
        if (portable.isPortable() && !portable.isLocalAsrInstalled()) return;
        UserProvider local = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getPreset, PRESET_LOCAL)
                .last("LIMIT 1"));
        if (local == null) {
            long count = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                    .eq(UserProvider::getUserId, userId));
            local = new UserProvider();
            local.setUserId(userId);
            local.setScope(SCOPE_USER);
            local.setKind(KIND_ASR);
            local.setPreset(PRESET_LOCAL);
            local.setName("内置 FunASR");
            local.setEnabled(0);
            local.setSortOrder((int) count);
            local.setCreatedAt(LocalDateTime.now());
            local.setUpdatedAt(LocalDateTime.now());
            mapper.insert(local);
        }
        List<UserProviderModel> models = modelsOf(local.getId());
        UserProviderModel lm = models.stream().filter(m -> KIND_ASR.equals(m.getKind())).findFirst().orElse(null);
        if (lm == null) {
            lm = new UserProviderModel();
            lm.setUserId(userId);
            lm.setProviderId(local.getId());
            lm.setKind(KIND_ASR);
            lm.setModel("FunASR");
            lm.setSortOrder(0);
            lm.setCreatedAt(LocalDateTime.now());
            lm.setUpdatedAt(LocalDateTime.now());
            modelMapper.insert(lm);
        }
        if (roleModelId(userId, ROLE_ASR) == null) {
            upsertRole(userId, ROLE_ASR, lm.getId());
        }
    }

    private String checkedName(String name, String preset) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = PRESET_CUSTOM.equals(preset) ? "自定义供应商" : preset;
        if (n.length() > 32) throw new BizException("供应商名称过长（≤32 字）");
        return n;
    }

    private String normalizePreset(String preset) {
        return preset == null || preset.isBlank() ? PRESET_CUSTOM : preset.trim().toLowerCase();
    }

    private String normalizeKind(String kind) {
        if (KIND_LLM.equals(kind) || KIND_CHAT.equals(kind)) return KIND_LLM;
        if (KIND_ASR.equals(kind)) return KIND_ASR;
        throw new BizException("无效的模型类型");
    }

    private String normalizeRole(String role) {
        if (ROLE_LLM.equals(role) || ROLE_CHAT.equals(role) || ROLE_ASR.equals(role)) return role;
        throw new BizException("无效的用途类型");
    }

    private String checkKind(String kind) {
        if (KIND_LLM.equals(kind) || KIND_ASR.equals(kind) || KIND_CHAT.equals(kind)) return kind;
        throw new BizException("无效的供应商类型");
    }

    private UserProvider mustOwned(LoginUser user, long id) {
        UserProvider p = mapper.selectById(id);
        if (p == null) throw BizException.notFound("供应商不存在");
        boolean platformCard = PLATFORM_USER_ID == p.getUserId();
        if (!p.getUserId().equals(user.id()) && !(platformCard && user.isStaff())) {
            throw BizException.notFound("供应商不存在");
        }
        return p;
    }

    private UserProviderModel mustOwnedModel(LoginUser user, long modelId) {
        UserProviderModel m = modelMapper.selectById(modelId);
        if (m == null) throw BizException.notFound("模型不存在");
        boolean platformCard = PLATFORM_USER_ID == m.getUserId();
        if (!m.getUserId().equals(user.id()) && !(platformCard && user.isStaff())) {
            throw BizException.notFound("模型不存在");
        }
        return m;
    }

    /** 按供应商预设能力 + 模型名关键字把 /models 列表分成 大模型 / 语音识别 / 其他 */
    static void classifyRemoteModels(String presetRaw, List<String> all,
                                     List<String> llm, List<String> asr, List<String> other) {
        String preset = presetRaw == null ? "" : presetRaw.trim().toLowerCase();
        boolean asrOnly = ASR_ONLY_PRESETS.contains(preset);
        boolean llmOnly = LLM_ONLY_PRESETS.contains(preset);
        for (String id : all) {
            if (asrOnly) {
                asr.add(id);
            } else if (llmOnly) {
                if (OTHER_MODEL_NAME.matcher(id).find()) other.add(id);
                else llm.add(id);
            } else {
                // 混合能力供应商（OpenAI / 硅基流动 / 通义千问 / 老 bailian / Groq / 自定义等）：按模型名区分
                if (ASR_MODEL_NAME.matcher(id).find()) asr.add(id);
                else if (OTHER_MODEL_NAME.matcher(id).find()) other.add(id);
                else llm.add(id);
            }
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        String msg = t.getMessage();
        return msg == null || msg.isBlank() ? t.getClass().getSimpleName() : msg;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
