package com.vid2note.user;

import com.vid2note.asr.BailianAsrClient;
import com.vid2note.asr.CloudAsrClient;
import com.vid2note.asr.VolcanoAsrClient;
import com.vid2note.asr.VolcanoEndpoints;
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
            return new SettingsVO(false, false, false, false, false, false, false, false, "llm", false, false, "zh", "en", null, null, false, null, false, true, false, false, false, "point", "full", false, false,
                    true, true, "D:\\Videos", true, false, true, false, false, null, 10,
                    AiProfile.DEFAULT_NAME, java.util.List.of(AiProfile.DEFAULT_SUGGESTION));
        }
        String provider = s.getDictProvider() == null || s.getDictProvider().isBlank() ? "llm" : s.getDictProvider();
        String tsMode = s.getSummaryTsMode() == null || s.getSummaryTsMode().isBlank() ? "point" : s.getSummaryTsMode();
        String roots = s.getLocalMediaRoots() == null || s.getLocalMediaRoots().isBlank() ? "D:\\Videos" : s.getLocalMediaRoots();
        int backfill = s.getFollowBackfill() == null || s.getFollowBackfill() <= 0 ? 10 : s.getFollowBackfill();
        return new SettingsVO(on(s.getLlmNoThinking()),
                s.getBilibiliCookieEnc() != null,
                s.getDouyinCookieEnc() != null,
                s.getYoutubeCookieEnc() != null,
                s.getTwitterCookieEnc() != null,
                s.getInstagramCookieEnc() != null,
                s.getFacebookCookieEnc() != null,
                on(s.getNoSummary()),
                provider,
                s.getDictYoudaoKey() != null && s.getDictYoudaoSecretEnc() != null,
                s.getDictBaiduAppid() != null && s.getDictBaiduSecretEnc() != null,
                // 第一/第二语言（2026-12-28 #105）：默认 zh / en，保证两者不同
                LanguageOptions.first(s),
                LanguageOptions.second(s),
                s.getLearnRepeatCount(),
                s.getLearnRepeatPauseSec(),
                on(s.getLearnPauseHidden()),
                s.getLearnPronVoice(),
                on(s.getLearnListDualSub()),
                // 词块级高亮：NULL=默认开
                defaultOn(s.getLearnChunkHints()),
                // 整句 IPA：默认关
                on(s.getLearnSentIpa()),
                on(s.getRegenOldHintOff()),
                on(s.getBilingualSubAuto()),
                // 总结定位时间戳格式：空=单点（默认）
                tsMode,
                // 总结方式：NULL/非法=全文单次（默认）
                normalizeSummaryMode(s.getSummaryMode()),
                // 总结/导图默认语言（#105）：NULL/0=第一语言（默认），1=视频语言
                LanguageOptions.videoLanguageDefault(s),
                // 翻译同步（#105）：默认关（原文译文都改时弹窗让用户选）
                on(s.getTranslationAutoSync()),
                // 重新生成文稿清空收藏/笔记：默认开
                defaultOn(s.getRegenClearLearn()),
                defaultOn(s.getRegenClearPrompt()),
                // 本地媒体库根目录：空=默认 D:\Videos
                roots,
                // 双语字幕关联：NULL=默认开启
                defaultOn(s.getSubBilingualLink()),
                // 转写说话人分离：默认关（只影响之后转写/重生成文稿的任务）
                on(s.getSpeakerDiarization()),
                // 词块标注生成开关：默认开（只影响之后生成/重新生成的任务）
                defaultOn(s.getChunkAnnotation()),
                // 文稿标点优先：默认关（开启后字幕无标点的任务改走语音识别）
                on(s.getPunctPreferAsr()),
                // 词汇表展开自动发音：默认关（#12 2026-11-17）
                on(s.getLearnVocabAutoPron()),
                // AI 助手人设（#65 L3）：空=默认口径
                s.getAiPersona(),
                // 关注回填条数（#47）：NULL/0=默认 10
                backfill,
                // AI 助手名称与空会话推荐问题（2026-12-18）：NULL → 默认 Vino / 默认单条
                AiProfile.name(s.getAiName()),
                AiProfile.suggestions(s.getAiSuggestions()));
    }

    private static boolean on(Integer v) {
        return v != null && v == 1;
    }

    private static boolean defaultOn(Integer v) {
        return v == null || v == 1;
    }

    /** 总结方式归一：chunked（忽略大小写/空白）→ chunked，其余（含 null/非法）→ full */
    static String normalizeSummaryMode(String v) {
        return "chunked".equalsIgnoreCase(v == null ? "" : v.trim()) ? "chunked" : "full";
    }

    public void save(long userId, SaveSettingsReq req) {
        UserSetting s = mapper.selectById(userId);
        if (s == null) {
            s = new UserSetting();
            s.setUserId(userId);
            s.setNoSummary(0);
        }
        applyCookies(userId, req, s);
        applyFlags(req, s);
        applyModes(req, s);
        applyLearn(req, s);
        applyDict(userId, req, s);
        applyMisc(req, s);
        persist(userId, req, s);
        log.info("设置已保存: userId={}", userId);
    }

    private void applyCookies(long userId, SaveSettingsReq req, UserSetting s) {
        applyCookie(userId, com.vid2note.common.util.Platforms.BILIBILI,
                req.clearBilibiliCookie(), req.bilibiliCookie(), s);
        applyCookie(userId, com.vid2note.common.util.Platforms.DOUYIN,
                req.clearDouyinCookie(), req.douyinCookie(), s);
        applyCookie(userId, com.vid2note.common.util.Platforms.YOUTUBE,
                req.clearYoutubeCookie(), req.youtubeCookie(), s);
        applyCookie(userId, com.vid2note.common.util.Platforms.TWITTER,
                req.clearTwitterCookie(), req.twitterCookie(), s);
        applyCookie(userId, com.vid2note.common.util.Platforms.INSTAGRAM,
                req.clearInstagramCookie(), req.instagramCookie(), s);
        applyCookie(userId, com.vid2note.common.util.Platforms.FACEBOOK,
                req.clearFacebookCookie(), req.facebookCookie(), s);
    }

    private void applyCookie(long userId, String platform, Boolean clear, String value, UserSetting s) {
        if (Boolean.TRUE.equals(clear)) {
            clearCookie(userId, platform, s);
            cookieMeta.clearMeta(userId, platform);
        } else if (value != null && !value.isBlank()) {
            setCookie(platform, crypto.encrypt(value.trim()), s);
            cookieMeta.markSaved(userId, platform);
        }
    }

    private void clearCookie(long userId, String platform, UserSetting s) {
        switch (platform) {
            case com.vid2note.common.util.Platforms.BILIBILI -> {
                mapper.clearBilibiliCookie(userId);
                s.setBilibiliCookieEnc(null);
            }
            case com.vid2note.common.util.Platforms.DOUYIN -> {
                mapper.clearDouyinCookie(userId);
                s.setDouyinCookieEnc(null);
            }
            case com.vid2note.common.util.Platforms.YOUTUBE -> {
                mapper.clearYoutubeCookie(userId);
                s.setYoutubeCookieEnc(null);
            }
            case com.vid2note.common.util.Platforms.TWITTER -> {
                mapper.clearTwitterCookie(userId);
                s.setTwitterCookieEnc(null);
            }
            case com.vid2note.common.util.Platforms.INSTAGRAM -> {
                mapper.clearInstagramCookie(userId);
                s.setInstagramCookieEnc(null);
            }
            case com.vid2note.common.util.Platforms.FACEBOOK -> {
                mapper.clearFacebookCookie(userId);
                s.setFacebookCookieEnc(null);
            }
            default -> {
                // 未知平台不处理
            }
        }
    }

    private static void setCookie(String platform, byte[] enc, UserSetting s) {
        switch (platform) {
            case com.vid2note.common.util.Platforms.BILIBILI -> s.setBilibiliCookieEnc(enc);
            case com.vid2note.common.util.Platforms.DOUYIN -> s.setDouyinCookieEnc(enc);
            case com.vid2note.common.util.Platforms.YOUTUBE -> s.setYoutubeCookieEnc(enc);
            case com.vid2note.common.util.Platforms.TWITTER -> s.setTwitterCookieEnc(enc);
            case com.vid2note.common.util.Platforms.INSTAGRAM -> s.setInstagramCookieEnc(enc);
            case com.vid2note.common.util.Platforms.FACEBOOK -> s.setFacebookCookieEnc(enc);
            default -> {
                // 未知平台不处理
            }
        }
    }

    /** 布尔开关：不传（null）=保持原值 */
    private static void applyFlags(SaveSettingsReq req, UserSetting s) {
        setFlag(req.noThinking(), s::setLlmNoThinking);
        setFlag(req.noSummary(), s::setNoSummary);
        setFlag(req.regenOldHintOff(), s::setRegenOldHintOff);
        setFlag(req.bilingualSubAuto(), s::setBilingualSubAuto);
        setFlag(req.summaryVideoLanguageDefault(), s::setSummaryVideoLanguageDefault);
        setFlag(req.translationAutoSync(), s::setTranslationAutoSync);
        setFlag(req.subBilingualLink(), s::setSubBilingualLink);
        setFlag(req.speakerDiarization(), s::setSpeakerDiarization);
        setFlag(req.chunkAnnotation(), s::setChunkAnnotation);
        setFlag(req.punctPreferAsr(), s::setPunctPreferAsr);
        setFlag(req.regenClearLearn(), s::setRegenClearLearn);
        setFlag(req.regenClearPrompt(), s::setRegenClearPrompt);
        setFlag(req.learnPauseHidden(), s::setLearnPauseHidden);
        setFlag(req.learnListDualSub(), s::setLearnListDualSub);
        setFlag(req.learnChunkHints(), s::setLearnChunkHints);
        setFlag(req.learnSentIpa(), s::setLearnSentIpa);
        setFlag(req.learnVocabAutoPron(), s::setLearnVocabAutoPron);
    }

    private static void setFlag(Boolean v, java.util.function.Consumer<Integer> setter) {
        if (v != null) {
            setter.accept(v ? 1 : 0);
        }
    }

    private static void applyModes(SaveSettingsReq req, UserSetting s) {
        // 总结定位时间戳格式：point=单点（默认）/ range=时间段；非法值归一为 point
        if (req.summaryTsMode() != null) {
            s.setSummaryTsMode("range".equalsIgnoreCase(req.summaryTsMode().trim()) ? "range" : "point");
        }
        // 总结方式：full=全文单次（默认）/ chunked=分段摘要；不传=保持原值
        if (req.summaryMode() != null) {
            s.setSummaryMode(normalizeSummaryMode(req.summaryMode()));
        }
    }

    private static void applyLearn(SaveSettingsReq req, UserSetting s) {
        // 第一/第二语言（2026-12-28 #105）：值域校验；两者不能相同（单边改撞另一边自动互换，双边相同拒绝）
        applyLanguages(req, s);
        if (req.learnRepeatCount() != null) {
            int n = req.learnRepeatCount();
            s.setLearnRepeatCount(n >= 0 && n <= 9 ? n : null);
        }
        if (req.learnRepeatPauseSec() != null) {
            double n = req.learnRepeatPauseSec();
            // 0-30 秒、0.1s 步进（非法值忽略=保持原值）
            s.setLearnRepeatPauseSec(n >= 0 && n <= 30 && Math.round(n * 10) == n * 10 ? n : null);
        }
        if (req.learnPronVoice() != null) {
            String v = req.learnPronVoice().trim().toLowerCase();
            s.setLearnPronVoice(java.util.List.of("uk", "us", "off").contains(v) ? v : null);
        }
    }

    private static void applyLanguages(SaveSettingsReq req, UserSetting s) {
        String oldFirst = LanguageOptions.first(s);
        String oldSecond = LanguageOptions.second(s);
        String first = req.learnNativeLang() == null ? null : LanguageOptions.normalizeOrNull(req.learnNativeLang());
        if (req.learnNativeLang() != null && first == null) {
            throw new BizException("第一语言仅支持 zh / en / ja / ko");
        }
        String second = req.learnSecondLang() == null ? null : LanguageOptions.normalizeOrNull(req.learnSecondLang());
        if (req.learnSecondLang() != null && second == null) {
            throw new BizException("第二语言仅支持 zh / en / ja / ko");
        }
        if (first != null && second != null) {
            if (first.equals(second)) {
                throw new BizException("第一语言和第二语言不能相同");
            }
            s.setLearnNativeLang(first);
            s.setLearnSecondLang(second);
            return;
        }
        if (first != null) {
            s.setLearnNativeLang(first);
            if (first.equals(oldSecond)) {
                s.setLearnSecondLang(oldFirst);
            }
        }
        if (second != null) {
            s.setLearnSecondLang(second);
            if (second.equals(oldFirst)) {
                s.setLearnNativeLang(oldSecond);
            }
        }
    }

    /** 查词/翻译平台（语言学习模式）：provider 切换 + 有道/百度密钥保存（密钥留空=保持，clearYoudao/clearBaidu=清除） */
    private void applyDict(long userId, SaveSettingsReq req, UserSetting s) {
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
    }

    private static void applyMisc(SaveSettingsReq req, UserSetting s) {
        // 本地媒体库根目录：null=保持原值；非 null 逐行 trim 去空行，全空=恢复默认（置 null）
        if (req.localMediaRoots() != null) {
            String joined = java.util.Arrays.stream(req.localMediaRoots().split("\\r?\\n"))
                    .map(String::trim).filter(l -> !l.isEmpty())
                    .distinct()
                    .collect(java.util.stream.Collectors.joining("\n"));
            s.setLocalMediaRoots(joined.isEmpty() ? null : joined);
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
        // AI 助手名称/空会话推荐问题（2026-12-18）：null=保持原值
        if (req.aiName() != null) {
            s.setAiName(AiProfile.storeName(req.aiName()));
        }
        if (req.aiSuggestions() != null) {
            s.setAiSuggestions(AiProfile.storeSuggestions(req.aiSuggestions()));
        }
    }

    private void persist(long userId, SaveSettingsReq req, UserSetting s) {
        s.setUpdatedAt(LocalDateTime.now());
        if (mapper.selectById(userId) == null) {
            mapper.insert(s);
            return;
        }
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

    // ================= #93（2026-12-20）AI 助手设置白名单写入 =================

    /** AI 助手可修改的设置键（仅行为偏好；Cookie/API Key/密码等凭据类永不进入白名单） */
    public static final java.util.Set<String> AI_WRITABLE_SETTING_KEYS = java.util.Set.of(
            "llmNoThinking", "noSummary", "dictProvider",
            "learnNativeLang", "learnSecondLang", "learnRepeatCount", "learnRepeatPauseSec", "learnPauseHidden",
            "learnPronVoice", "learnListDualSub", "learnChunkHints", "learnSentIpa",
            "learnVocabAutoPron", "regenOldHintOff", "bilingualSubAuto", "summaryTsMode", "summaryMode",
            "summaryVideoLanguageDefault", "translationAutoSync",
            "regenClearLearn", "regenClearPrompt", "subBilingualLink", "speakerDiarization",
            "chunkAnnotation", "punctPreferAsr", "followBackfill", "aiName");

    private static final java.util.Set<String> BOOL_SETTING_KEYS = java.util.Set.of(
            "llmNoThinking", "noSummary", "learnPauseHidden", "learnListDualSub", "learnChunkHints",
            "learnSentIpa", "learnVocabAutoPron", "regenOldHintOff", "bilingualSubAuto",
            "regenClearLearn", "regenClearPrompt", "subBilingualLink", "speakerDiarization",
            "chunkAnnotation", "punctPreferAsr", "summaryVideoLanguageDefault", "translationAutoSync");

    private static final java.util.Map<String, java.util.List<String>> ENUM_SETTING_VALUES = java.util.Map.of(
            "dictProvider", java.util.List.of("llm", "youdao", "baidu"),
            "learnNativeLang", java.util.List.of("zh", "en", "ja", "ko"),
            "learnSecondLang", java.util.List.of("zh", "en", "ja", "ko"),
            "learnPronVoice", java.util.List.of("uk", "us", "off"),
            "summaryTsMode", java.util.List.of("point", "range"),
            "summaryMode", java.util.List.of("full", "chunked"));

    /**
     * 校验并归一一个 AI 可写设置项（#93）：不落库，返回与 SettingsVO 同语义的归一值；
     * 非白名单键 / 非法值直接抛 BizException。供确认卡片预览与 aiUpdateSetting 共用。
     */
    public Object aiNormalizeSetting(String key, Object rawValue) {
        if (key == null || !AI_WRITABLE_SETTING_KEYS.contains(key)) {
            throw new BizException("不允许修改的设置项：" + key + "（仅行为偏好白名单可改，凭据/Cookie 类不可由 AI 修改）");
        }
        if (BOOL_SETTING_KEYS.contains(key)) {
            return boolOf(key, rawValue);
        }
        java.util.List<String> allowed = ENUM_SETTING_VALUES.get(key);
        if (allowed != null) {
            return enumOf(key, rawValue, allowed);
        }
        return switch (key) {
            case "learnRepeatCount" -> repeatCountOf(key, rawValue);
            case "learnRepeatPauseSec" -> repeatPauseSecOf(key, rawValue);
            case "followBackfill" -> followBackfillOf(key, rawValue);
            case "aiName" -> AiProfile.name(strOf(key, rawValue));
            default -> throw new BizException("不允许修改的设置项：" + key);
        };
    }

    private static String enumOf(String key, Object rawValue, java.util.List<String> allowed) {
        String v = strOf(key, rawValue).trim().toLowerCase();
        if (!allowed.contains(v)) {
            throw new BizException(key + " 取值只能是 " + String.join(" / ", allowed));
        }
        return v;
    }

    private static int repeatCountOf(String key, Object rawValue) {
        int n = intOf(key, rawValue);
        if (n < 0 || n > 9) {
            throw new BizException("learnRepeatCount 范围 0~9");
        }
        return n;
    }

    private static double repeatPauseSecOf(String key, Object rawValue) {
        double n = doubleOf(key, rawValue);
        if (n < 0 || n > 30 || Math.round(n * 10) != n * 10) {
            throw new BizException("learnRepeatPauseSec 范围 0~30，步进 0.1");
        }
        return n;
    }

    private static int followBackfillOf(String key, Object rawValue) {
        int n = intOf(key, rawValue);
        return n <= 0 ? 10 : Math.min(n, 50);
    }

    /** AI 助手写设置（#93）：按白名单键更新单个设置项并即时读库生效 */
    public void aiUpdateSetting(long userId, String key, Object rawValue) {
        Object norm = aiNormalizeSetting(key, rawValue);
        UserSetting s = mapper.selectById(userId);
        if (s == null) {
            s = new UserSetting();
            s.setUserId(userId);
            s.setNoSummary(0);
        }
        if (norm instanceof Boolean b) {
            applyAiFlagFirst(s, key, b);
            applyAiFlagRest(s, key, b);
        } else {
            applyAiValue(s, key, norm);
        }
        s.setUpdatedAt(LocalDateTime.now());
        if (mapper.selectById(userId) == null) {
            mapper.insert(s);
        } else {
            mapper.updateById(s);
        }
        log.info("AI 助手已修改设置: userId={}, key={}", userId, key);
    }

    private static int flagInt(boolean b) {
        return b ? 1 : 0;
    }

    private static void applyAiFlagFirst(UserSetting s, String key, boolean v) {
        switch (key) {
            case "llmNoThinking" -> s.setLlmNoThinking(flagInt(v));
            case "noSummary" -> s.setNoSummary(flagInt(v));
            case "learnPauseHidden" -> s.setLearnPauseHidden(flagInt(v));
            case "learnListDualSub" -> s.setLearnListDualSub(flagInt(v));
            case "learnChunkHints" -> s.setLearnChunkHints(flagInt(v));
            case "learnSentIpa" -> s.setLearnSentIpa(flagInt(v));
            case "learnVocabAutoPron" -> s.setLearnVocabAutoPron(flagInt(v));
            case "regenOldHintOff" -> s.setRegenOldHintOff(flagInt(v));
            default -> {
                // 其余布尔键由 applyAiFlagRest 处理
            }
        }
    }

    private static void applyAiFlagRest(UserSetting s, String key, boolean v) {
        switch (key) {
            case "bilingualSubAuto" -> s.setBilingualSubAuto(flagInt(v));
            case "regenClearLearn" -> s.setRegenClearLearn(flagInt(v));
            case "regenClearPrompt" -> s.setRegenClearPrompt(flagInt(v));
            case "subBilingualLink" -> s.setSubBilingualLink(flagInt(v));
            case "speakerDiarization" -> s.setSpeakerDiarization(flagInt(v));
            case "chunkAnnotation" -> s.setChunkAnnotation(flagInt(v));
            case "punctPreferAsr" -> s.setPunctPreferAsr(flagInt(v));
            case "summaryVideoLanguageDefault" -> s.setSummaryVideoLanguageDefault(flagInt(v));
            case "translationAutoSync" -> s.setTranslationAutoSync(flagInt(v));
            default -> {
                // 非布尔键不处理
            }
        }
    }

    private static void applyAiValue(UserSetting s, String key, Object norm) {
        switch (key) {
            case "dictProvider" -> s.setDictProvider("llm".equals(norm) ? null : (String) norm);
            case "learnNativeLang", "learnSecondLang" -> applyAiLanguage(s, key, (String) norm);
            case "learnRepeatCount" -> s.setLearnRepeatCount((Integer) norm);
            case "learnRepeatPauseSec" -> s.setLearnRepeatPauseSec((Double) norm);
            case "learnPronVoice" -> s.setLearnPronVoice((String) norm);
            case "summaryTsMode" -> s.setSummaryTsMode((String) norm);
            case "summaryMode" -> s.setSummaryMode((String) norm);
            case "followBackfill" -> s.setFollowBackfill((Integer) norm);
            case "aiName" -> s.setAiName((String) norm);
            default -> {
                // 非枚举/数值键不处理
            }
        }
    }

    // -------------------- 第一/第二语言公共规则（2026-12-28 #105） --------------------

    /** AI 单键改语言：撞到另一语言时自动互换，保证第一/第二语言始终不同 */
    private static void applyAiLanguage(UserSetting s, String key, String lang) {
        String first = LanguageOptions.first(s);
        String second = LanguageOptions.second(s);
        if ("learnNativeLang".equals(key)) {
            if (lang.equals(second)) {
                s.setLearnNativeLang(lang);
                s.setLearnSecondLang(first);
            } else {
                s.setLearnNativeLang(lang);
            }
        } else {
            if (lang.equals(first)) {
                s.setLearnSecondLang(lang);
                s.setLearnNativeLang(second);
            } else {
                s.setLearnSecondLang(lang);
            }
        }
    }

    private static boolean boolOf(String key, Object v) {
        if (v instanceof Boolean b) return b;
        String s = v == null ? "" : String.valueOf(v).trim().toLowerCase();
        if (java.util.List.of("true", "1", "on", "yes", "开", "开启").contains(s)) return true;
        if (java.util.List.of("false", "0", "off", "no", "关", "关闭").contains(s)) return false;
        throw new BizException(key + " 需要布尔值（true/false）");
    }

    private static int intOf(String key, Object v) {
        if (v instanceof Number n) return (int) Math.round(n.doubleValue());
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (Exception e) {
            throw new BizException(key + " 需要整数");
        }
    }

    private static double doubleOf(String key, Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (Exception e) {
            throw new BizException(key + " 需要数字");
        }
    }

    private static String strOf(String key, Object v) {
        if (v == null) throw new BizException(key + " 不能为空");
        return String.valueOf(v);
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
                throw new BizException("请填写火山方舟的 API Key");
            }
            return volcanoAsrClient.test(apiKey, VolcanoEndpoints.resolve(baseUrl));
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
