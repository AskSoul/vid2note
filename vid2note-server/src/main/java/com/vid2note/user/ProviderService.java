package com.vid2note.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.PortableCapabilities;
import com.vid2note.llm.LlmClient;
import com.vid2note.pipeline.TaskContext;
import com.vid2note.user.dto.ProviderTestResult;
import com.vid2note.user.dto.ProviderVO;
import com.vid2note.user.dto.SaveProviderReq;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 用户自配供应商（大模型 / 语音识别）：CRUD + 启用切换 + 连通性测试。
 * 不变量：同一用户同一 kind 至多一条 enabled=1（流水线与测试都只读它）；
 * ASR 恒有「内置 FunASR」兜底行（用户删光云端供应商时自动重建），LLM 允许为空（=仅生成文稿）。
 */
@Service
public class ProviderService {

    private static final Logger log = LoggerFactory.getLogger(ProviderService.class);

    public static final String KIND_LLM = "llm";
    public static final String KIND_ASR = "asr";
    /** 对话专用卡（2026-11-16 AI 助手二期）：AI 助手聊天独立槽位，无专用卡回退 KIND_LLM 启用卡 */
    public static final String KIND_CHAT = "chat";
    /** 平台卡（C 端素材库）：user_id=0 + scope=platform，买家无自配卡时自动回退使用 */
    public static final long PLATFORM_USER_ID = 0L;
    public static final String SCOPE_USER = "user";
    public static final String SCOPE_PLATFORM = "platform";
    public static final String PRESET_CUSTOM = "custom";
    public static final String PRESET_LOCAL = "local";
    public static final String PRESET_VOLCANO = "volcano";
    /** 百炼原生语音接口（qwen-audio-3.1-asr-flash，非 OpenAI Whisper 协议） */
    public static final String PRESET_BAILIAN = "bailian";
    /** 每用户每 kind 数量上限（防滥用；正常用量远达不到） */
    private static final int MAX_PER_KIND = 20;

    private final UserProviderMapper mapper;
    private final SecretCrypto crypto;
    private final LlmClient llmClient;
    private final CloudAsrClient cloudAsrClient;
    private final VolcanoAsrClient volcanoAsrClient;
    private final BailianAsrClient bailianAsrClient;
    private final PortableCapabilities portable;

    public ProviderService(UserProviderMapper mapper, SecretCrypto crypto, LlmClient llmClient,
                           CloudAsrClient cloudAsrClient, VolcanoAsrClient volcanoAsrClient,
                           BailianAsrClient bailianAsrClient, PortableCapabilities portable) {
        this.mapper = mapper;
        this.crypto = crypto;
        this.llmClient = llmClient;
        this.cloudAsrClient = cloudAsrClient;
        this.volcanoAsrClient = volcanoAsrClient;
        this.bailianAsrClient = bailianAsrClient;
        this.portable = portable;
    }

    // ---------- 查询 ----------

    public List<ProviderVO> list(LoginUser user, String kind, Boolean platform) {
        checkKind(kind);
        // 平台卡列表（员工管理发货供应商）：user_id=0 的 platform 行
        if (Boolean.TRUE.equals(platform) && user.isStaff()) {
            return mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                            .eq(UserProvider::getUserId, PLATFORM_USER_ID)
                            .eq(UserProvider::getScope, SCOPE_PLATFORM)
                            .eq(UserProvider::getKind, kind)
                            .orderByAsc(UserProvider::getSortOrder)
                            .orderByAsc(UserProvider::getId))
                    .stream().map(this::toVO).toList();
        }
        if (KIND_ASR.equals(kind)) {
            ensureLocalAsr(user.id());
        }
        boolean hideLocal = KIND_ASR.equals(kind) && portable.isPortable() && !portable.isLocalAsrInstalled();
        return mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                        .eq(UserProvider::getUserId, user.id())
                        .eq(UserProvider::getKind, kind)
                        .orderByAsc(UserProvider::getSortOrder)
                        .orderByAsc(UserProvider::getId))
                .stream()
                .filter(p -> !(hideLocal && PRESET_LOCAL.equals(p.getPreset())))
                .map(this::toVO).toList();
    }

    /** 流水线用：当前启用的供应商（用户无启用卡 → 回退平台卡，买家即走豆包平台卡） */
    public UserProvider active(long userId, String kind) {
        UserProvider p = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getKind, kind)
                .eq(UserProvider::getEnabled, 1)
                .last("LIMIT 1"));
        // 便携版未安装本地 ASR 扩展时，库里可能残留旧的 local 行：不作为启用项返回（避免流水线误走本地）
        if (p != null && KIND_ASR.equals(kind) && PRESET_LOCAL.equals(p.getPreset()) && !portable.isLocalAsrInstalled()) {
            p = null;
        }
        if (p != null) {
            return p;
        }
        // 对话专用卡缺省回退大模型启用卡（2026-11-16 AI 助手二期）
        if (KIND_CHAT.equals(kind)) {
            return active(userId, KIND_LLM);
        }
        return mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, PLATFORM_USER_ID)
                .eq(UserProvider::getScope, SCOPE_PLATFORM)
                .eq(UserProvider::getKind, kind)
                .eq(UserProvider::getEnabled, 1)
                .last("LIMIT 1"));
    }

    /** ★2026-12-08 #6④：按 id 取「本人可用的对话卡」。用于 AI 助手面板内切换模型卡。
     *  校验：属于本人 + kind 为 llm/chat + enabled；任一不满足返回 null（调用方回退默认卡）。
     *  不允许跨用户取卡（防越权读别人的 key）。 */
    public UserProvider chatProviderById(long userId, Long providerId) {
        if (providerId == null || providerId <= 0) {
            return null;
        }
        UserProvider p = mapper.selectById(providerId);
        if (p == null || p.getUserId() == null || p.getUserId() != userId) {
            return null;
        }
        String kind = p.getKind();
        if (!KIND_LLM.equals(kind) && !KIND_CHAT.equals(kind)) {
            return null;
        }
        if (p.getEnabled() == null || p.getEnabled() != 1) {
            return null;
        }
        return p;
    }

    // ---------- CRUD ----------

    public ProviderVO create(LoginUser user, SaveProviderReq req) {
        String kind = checkKind(req.kind());
        String preset = normalizePreset(req.preset());
        // 平台卡：员工专属（platform=true 时挂到 user_id=0 作用域，供买家回退）
        boolean platformCard = Boolean.TRUE.equals(req.platform()) && user.isStaff();
        long owner = platformCard ? PLATFORM_USER_ID : user.id();
        long count = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, owner)
                .eq(UserProvider::getKind, kind));
        if (count >= MAX_PER_KIND) {
            throw new BizException("最多添加 " + MAX_PER_KIND + " 个供应商");
        }
        if (KIND_ASR.equals(kind) && PRESET_LOCAL.equals(preset)) {
            if (portable.isPortable() && !portable.isLocalAsrInstalled()) {
                throw new BizException("本地语音识别扩展包尚未安装，请在设置→语音识别下载安装");
            }
            boolean exists = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                    .eq(UserProvider::getUserId, owner)
                    .eq(UserProvider::getKind, kind)
                    .eq(UserProvider::getPreset, PRESET_LOCAL)) > 0;
            if (exists) {
                throw new BizException("内置 FunASR 引擎已存在，无需重复添加");
            }
        }
        UserProvider p = new UserProvider();
        p.setUserId(owner);
        p.setScope(platformCard ? SCOPE_PLATFORM : SCOPE_USER);
        p.setKind(kind);
        p.setPreset(preset);
        p.setName(checkedName(req.name(), preset));
        applyConfig(p, req);
        validate(kind, preset, p);
        p.setEnabled(count == 0 ? 1 : 0);
        p.setSortOrder((int) count); // 新卡片排末尾
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        mapper.insert(p);
        log.info("供应商已添加: userId={}, scope={}, kind={}, name={}, preset={}",
                owner, p.getScope(), kind, p.getName(), preset);
        return toVO(p);
    }

    public ProviderVO update(LoginUser user, long id, SaveProviderReq req) {
        UserProvider p = mustOwned(user, id);
        p.setName(checkedName(req.name(), p.getPreset()));
        applyConfig(p, req);
        validate(p.getKind(), p.getPreset(), p);
        p.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(p);
        return toVO(p);
    }

    /** 启用切换：同 owner 同 kind 其余全部置 0（平台卡=0 号 owner） */
    @Transactional
    public void enable(LoginUser user, long id) {
        UserProvider p = mustOwned(user, id);
        mapper.disableAll(p.getUserId(), p.getKind());
        p.setEnabled(1);
        p.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(p);
        log.info("供应商已启用: userId={}, kind={}, id={}", p.getUserId(), p.getKind(), id);
    }

    public void delete(LoginUser user, long id) {
        UserProvider p = mustOwned(user, id);
        if (KIND_ASR.equals(p.getKind()) && PRESET_LOCAL.equals(p.getPreset())) {
            throw new BizException("内置 FunASR 引擎不可删除");
        }
        boolean wasEnabled = p.getEnabled() != null && p.getEnabled() == 1;
        boolean ownRow = p.getUserId().equals(user.id());
        mapper.deleteById(id);
        if (wasEnabled) {
            // 被删的是启用行：ASR 回退内置 FunASR，LLM 启用排最前的剩余项（无剩余=仅生成文稿）
            if (KIND_ASR.equals(p.getKind()) && ownRow) {
                ensureLocalAsr(user.id());
            }
            UserProvider first = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                    .eq(UserProvider::getUserId, p.getUserId())
                    .eq(UserProvider::getKind, p.getKind())
                    .orderByAsc(UserProvider::getSortOrder)
                    .orderByAsc(UserProvider::getId)
                    .last("LIMIT 1"));
            if (first != null) {
                first.setEnabled(1);
                mapper.updateById(first);
            }
        }
        log.info("供应商已删除: userId={}, kind={}, id={}", p.getUserId(), p.getKind(), id);
    }

    // ---------- 测试 ----------

    /** 卡片拖拽排序：按前端给定的 id 顺序落 sort_order=0..n-1（未包含的行保留原值） */
    @Transactional
    public void reorder(LoginUser user, String kind, List<Long> ids) {
        String k = checkKind(kind);
        for (int i = 0; i < ids.size(); i++) {
            UserProvider p = mustOwned(user, ids.get(i));
            if (!k.equals(p.getKind())) {
                throw new BizException("供应商类型不匹配");
            }
            p.setSortOrder(i);
            p.setUpdatedAt(LocalDateTime.now());
            mapper.updateById(p);
        }
    }

    public ProviderTestResult test(LoginUser user, long id) {
        UserProvider p = mustOwned(user, id);
        long start = System.currentTimeMillis();
        if (KIND_LLM.equals(p.getKind())) {
            LlmClient.LlmTestResult r = llmClient.test(p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()), p.getModel());
            return new ProviderTestResult(r.ok(), r.latencyMs(), r.message());
        }
        if (PRESET_LOCAL.equals(p.getPreset())) {
            return new ProviderTestResult(true, 0, "内置本地引擎，无需测试");
        }
        CloudAsrClient.TestResult r;
        if (PRESET_VOLCANO.equals(p.getPreset())) {
            r = volcanoAsrClient.test(volcanoKeyOf(p), p.getBaseUrl());
        } else if (PRESET_BAILIAN.equals(p.getPreset())) {
            CloudAsrClient.TestResult br = bailianAsrClient.test(p.getBaseUrl(),
                    crypto.decrypt(p.getApiKeyEnc()), p.getModel());
            return new ProviderTestResult(br.ok(), br.latencyMs(), br.message());
        } else {
            r = cloudAsrClient.test(p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()));
        }
        return new ProviderTestResult(r.ok(), r.latencyMs(), r.message());
    }

    // ---------- 流水线支撑 ----------

    /** 启用中的 ASR 供应商 → 云端转写配置；local 或未启用返回 null（走内置 FunASR） */
    public TaskContext.CloudAsr cloudAsrOf(UserProvider p) {
        if (p == null || PRESET_LOCAL.equals(p.getPreset())) {
            return null;
        }
        if (PRESET_VOLCANO.equals(p.getPreset())) {
            return new TaskContext.CloudAsr("volcano", p.getBaseUrl(), volcanoKeyOf(p), null);
        }
        if (PRESET_BAILIAN.equals(p.getPreset())) {
            String model = p.getModel() == null || p.getModel().isBlank()
                    ? BailianAsrClient.DEFAULT_MODEL : p.getModel().trim();
            return new TaskContext.CloudAsr("bailian", p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()), model);
        }
        return new TaskContext.CloudAsr("cloud", p.getBaseUrl(), crypto.decrypt(p.getApiKeyEnc()), p.getModel());
    }

    public String decryptKey(UserProvider p) {
        return p == null ? null : crypto.decrypt(p.getApiKeyEnc());
    }

    /** 火山鉴权串：有 AppID（extra）时按旧版 "AppID:Token" 组合，新版方舟为单 API Key */
    private String volcanoKeyOf(UserProvider p) {
        String key = crypto.decrypt(p.getApiKeyEnc());
        String appId = p.getExtra();
        if (appId == null || appId.isBlank()) {
            return key;
        }
        return appId.trim() + ":" + (key == null ? "" : key.trim());
    }

    /** 便携版安装本地 ASR 扩展后调用：确保 local 卡存在并启用（其他 ASR 卡置灰） */
    @Transactional
    public void activateLocalAsr(long userId) {
        UserProvider local = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getKind, KIND_ASR)
                .eq(UserProvider::getPreset, PRESET_LOCAL)
                .last("LIMIT 1"));
        if (local == null) {
            long count = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                    .eq(UserProvider::getUserId, userId)
                    .eq(UserProvider::getKind, KIND_ASR));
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
        mapper.disableAll(userId, KIND_ASR);
        local.setEnabled(1);
        local.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(local);
        log.info("本地语音识别已启用: userId={}, providerId={}", userId, local.getId());
    }

    /** 便携版卸载本地 ASR 扩展时调用：删除 local 卡；若原为启用卡则启用排最前的剩余 ASR 卡 */
    @Transactional
    public void removeLocalAsr(long userId) {
        List<UserProvider> locals = mapper.selectList(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getKind, KIND_ASR)
                .eq(UserProvider::getPreset, PRESET_LOCAL));
        boolean wasEnabled = locals.stream().anyMatch(p -> p.getEnabled() != null && p.getEnabled() == 1);
        for (UserProvider p : locals) {
            mapper.deleteById(p.getId());
        }
        if (wasEnabled) {
            UserProvider first = mapper.selectOne(new LambdaQueryWrapper<UserProvider>()
                    .eq(UserProvider::getUserId, userId)
                    .eq(UserProvider::getKind, KIND_ASR)
                    .orderByAsc(UserProvider::getSortOrder)
                    .orderByAsc(UserProvider::getId)
                    .last("LIMIT 1"));
            if (first != null) {
                first.setEnabled(1);
                first.setUpdatedAt(LocalDateTime.now());
                mapper.updateById(first);
            }
        }
        log.info("本地语音识别卡已移除: userId={}, rows={}", userId, locals.size());
    }

    /** ASR 无任何行时重建内置 FunASR 兜底行（列表读取与删除兜底共用） */
    private void ensureLocalAsr(long userId) {
        // 便携版未安装扩展包时不自动生成内置 FunASR 卡（云端 ASR 或下载扩展包后才出现）
        if (portable.isPortable() && !portable.isLocalAsrInstalled()) {
            return;
        }
        boolean exists = mapper.selectCount(new LambdaQueryWrapper<UserProvider>()
                .eq(UserProvider::getUserId, userId)
                .eq(UserProvider::getKind, KIND_ASR)) > 0;
        if (exists) {
            return;
        }
        UserProvider p = new UserProvider();
        p.setUserId(userId);
        p.setKind(KIND_ASR);
        p.setPreset(PRESET_LOCAL);
        p.setName("内置 FunASR");
        p.setEnabled(1);
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        mapper.insert(p);
        log.info("已重建内置 FunASR 兜底供应商: userId={}", userId);
    }

    // ---------- 内部 ----------

    private ProviderVO toVO(UserProvider p) {
        return new ProviderVO(p.getId(), p.getKind(), p.getName(), p.getPreset(), p.getBaseUrl(),
                p.getModel(), crypto.mask(p.getApiKeyEnc()), p.getExtra(),
                p.getEnabled() != null && p.getEnabled() == 1);
    }

    private void applyConfig(UserProvider p, SaveProviderReq req) {
        if (req.baseUrl() != null) {
            p.setBaseUrl(req.baseUrl().isBlank() ? null : req.baseUrl().trim());
        }
        if (req.model() != null) {
            p.setModel(req.model().isBlank() ? null : req.model().trim());
        }
        if (req.apiKey() != null && !req.apiKey().isBlank()) {
            p.setApiKeyEnc(crypto.encrypt(req.apiKey().trim()));
        }
        if (req.extra() != null) {
            p.setExtra(req.extra().isBlank() ? null : req.extra().trim());
        }
    }

    /** 必填校验：LLM 一律要 Base URL+模型名；ASR 按引擎形态（volcano 要 Key，cloud 要 URL+模型，local 无要求） */
    private void validate(String kind, String preset, UserProvider p) {
        if (KIND_LLM.equals(kind)) {
            if (isBlank(p.getBaseUrl()) || isBlank(p.getModel())) {
                throw new BizException("请填写 Base URL 和模型名");
            }
            return;
        }
        if (PRESET_LOCAL.equals(preset)) {
            return;
        }
        if (PRESET_VOLCANO.equals(preset)) {
            if (p.getApiKeyEnc() == null) {
                throw new BizException("请填写火山豆包的 API Key");
            }
            return;
        }
        if (PRESET_BAILIAN.equals(preset)) {
            if (isBlank(p.getBaseUrl())) {
                throw new BizException("请填写百炼工作空间域名（如 https://llm-xxxx.cn-beijing.maas.aliyuncs.com）");
            }
            if (p.getApiKeyEnc() == null) {
                throw new BizException("请填写百炼 API Key");
            }
            return; // 模型名留空 = 默认 qwen-audio-3.1-asr-flash
        }
        if (isBlank(p.getBaseUrl()) || isBlank(p.getModel())) {
            throw new BizException("请填写 Base URL 和模型名");
        }
    }

    private String checkedName(String name, String preset) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            n = PRESET_CUSTOM.equals(preset) ? "自定义供应商" : preset;
        }
        if (n.length() > 32) {
            throw new BizException("供应商名称过长（≤32 字）");
        }
        return n;
    }

    private String normalizePreset(String preset) {
        String v = preset == null || preset.isBlank() ? PRESET_CUSTOM : preset.trim().toLowerCase();
        return v;
    }

    private String checkKind(String kind) {
        if (KIND_LLM.equals(kind) || KIND_ASR.equals(kind) || KIND_CHAT.equals(kind)) {
            return kind;
        }
        throw new BizException("无效的供应商类型");
    }

    private UserProvider mustOwned(LoginUser user, long id) {
        UserProvider p = mapper.selectById(id);
        if (p == null) {
            throw BizException.notFound("供应商不存在");
        }
        // 平台卡（user_id=0）允许员工统一管理；其余严格归属
        boolean platformCard = PLATFORM_USER_ID == p.getUserId();
        if (!p.getUserId().equals(user.id()) && !(platformCard && user.isStaff())) {
            throw BizException.notFound("供应商不存在");
        }
        return p;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
