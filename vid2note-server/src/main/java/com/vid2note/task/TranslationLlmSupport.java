package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.LanguageOptions;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/** 翻译语言选项：targetLang 目标语言码（回译为源时按参考原文推断/回退第一语言）；backToSource=回译到原文侧 */
record LangRule(String targetLang, boolean backToSource) {
}

/**
 * 翻译/同步的 LLM 调用与目标语言确定性校验（从 TaskTranslationService 抽出的 LLM 边界）：
 * - 总结整篇/块级翻译 + 导图节点文字数组翻译；
 * - 输出经 TranslationLanguageSupport 校验，首次不合格用更强提示重试 1 次，仍不合格报错不落盘。
 */
class TranslationLlmSupport {

    private static final Logger log = LoggerFactory.getLogger(TranslationLlmSupport.class);

    private final ObjectMapper om;
    private final SettingsService settingsService;
    private final ProviderService providerService;
    private final LlmClient llmClient;

    TranslationLlmSupport(ObjectMapper om, SettingsService settingsService,
                          ProviderService providerService, LlmClient llmClient) {
        this.om = om;
        this.settingsService = settingsService;
        this.providerService = providerService;
        this.llmClient = llmClient;
    }

    void ensureLlm(LoginUser user) {
        if (providerService.active(user.id(), ProviderService.KIND_LLM) == null) {
            throw new BizException("未配置大模型，无法翻译（请先在设置→供应商板块配置并启用）");
        }
    }

    String translateMarkdown(LoginUser user, String md, LangRule rule) {
        String target = LanguageOptions.displayName(rule.targetLang());
        String leader = rule.backToSource()
                ? "翻译回与参考原文相同的语言（若无法判断则使用" + target + "）"
                : "翻译为" + target;
        String system = "你是专业的翻译。请把用户提供的视频笔记总结 Markdown 完整" + leader + "。"
                + "目标语言：" + target + "（必须只输出目标语言；即使待翻译原文本身是中文，也必须翻译成目标语言，"
                + "不能输出中文或只做中文润色/改写；只输出译文本身，不要解释或代码围栏）。"
                + "要求：保持原有 Markdown 结构、标题层级、列表、代码块、链接、HTML 标签与时间标记（如【12:34】）原样保留；"
                + "专有名词可保留原文。";
        String src = md == null ? "" : md;
        return translateChecked(user, rule, system, src, src, src);
    }

    String translateBlock(LoginUser user, String block, String before, String after, LangRule rule) {
        String target = LanguageOptions.displayName(rule.targetLang());
        String leader = rule.backToSource()
                ? "翻译回与参考原文相同的语言（参考上下文为原文；若无法判断则使用" + target + "）"
                : "翻译为" + target;
        String system = "你是专业的翻译。只翻译用户给出的「待翻译块」，不要翻译参考上下文。"
                + "目标语言：" + target + "（必须只输出目标语言；即使待翻译块本身是中文，也必须翻译成目标语言，"
                + "不能输出中文或只做中文润色/改写；只输出译文块本身，不要解释或代码围栏；" + leader + "）。"
                + "要求：保持 Markdown 语法、列表、代码、链接、HTML 标签与时间标记（如【12:34】）原样；专有名词可保留原文。";
        String prompt = "上文（仅参考，不要翻译）：\n" + (before == null ? "" : before)
                + "\n\n待翻译块：\n" + block
                + "\n\n下文（仅参考，不要翻译）：\n" + (after == null ? "" : after);
        return translateChecked(user, rule, system, prompt, block, "待翻译块：\n" + block);
    }

    String translateMapTree(LoginUser user, JsonNode root, String targetLang) {
        List<String> contents = new ArrayList<>();
        TranslationMapSupport.collectContents(root, contents);
        String targetLabel = LanguageOptions.displayName(targetLang);
        String system = "你是专业的翻译。用户提供 JSON 字符串数组（视频导图节点文字，按树先序排列），"
                + "请逐条完整翻译为" + targetLabel + "。要求：输出严格 JSON 字符串数组，长度与顺序与输入完全一致，只含译文；"
                + "保留 <b> 等 HTML 标签与专有名词原文；不要输出解释、代码围栏或任何其他文字。";
        String input = om.valueToTree(contents).toString();
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            String sys = attempt == 1 ? system : system + " 重要：上一次输出不符合要求，本次必须只输出"
                    + targetLabel + "，不得输出原语言或原样返回。";
            String out = chat(user, sys, input);
            List<String> translated = TranslationMapSupport.parseTranslatedArray(om, out, contents.size());
            if (translated != null && validTranslatedArray(targetLang, contents, translated)) {
                JsonNode copy = root.deepCopy();
                TranslationMapSupport.replaceContents(copy, translated.iterator());
                try {
                    return om.writeValueAsString(copy);
                } catch (Exception e) {
                    last = new BizException("导图译文序列化失败");
                }
            } else if (translated == null) {
                last = new BizException("大模型返回的导图译文格式无效");
            } else {
                last = new BizException("翻译结果语言不符合目标语言（" + targetLabel + "），请重试");
            }
        }
        throw last != null ? last : new BizException("导图翻译失败");
    }

    private static boolean validTranslatedArray(String targetLang, List<String> sources, List<String> outputs) {
        for (int i = 0; i < sources.size(); i++) {
            if (!TranslationLanguageSupport.isValidTranslation(targetLang, sources.get(i), outputs.get(i))) {
                return false;
            }
        }
        return true;
    }

    private String chat(LoginUser user, String system, String prompt) {
        UserProvider p = providerService.active(user.id(), ProviderService.KIND_LLM);
        if (p == null) {
            throw new BizException("未配置大模型，无法翻译（请先在设置→供应商板块配置并启用）");
        }
        String apiKey = providerService.decryptKey(p);
        UserSetting st = settingsService.loadSetting(user.id());
        boolean noThinking = st != null && st.getLlmNoThinking() != null && st.getLlmNoThinking() == 1;
        List<LlmClient.ChatMessage> msgs = List.of(
                LlmClient.ChatMessage.system(system),
                LlmClient.ChatMessage.user(prompt));
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return llmClient.chatDirect(p.getBaseUrl(), apiKey, p.getModel(), msgs, null, noThinking);
            } catch (RuntimeException e) {
                last = e;
                log.warn("LLM 翻译调用失败（第 {} 次）: {}", attempt, e.getMessage());
                if (noThinking) {
                    noThinking = false;
                }
            }
        }
        throw last != null ? last : new BizException("翻译失败");
    }

    /** 翻译调用 + 目标语言校验：首次不合格用更强提示去掉上下文重试 1 次，仍不合格报错不落盘 */
    private String translateChecked(LoginUser user, LangRule rule, String system, String prompt,
                                    String source, String retryPrompt) {
        String out = cleanFence(chat(user, system, prompt));
        if (out.isBlank()) {
            throw new BizException("翻译结果为空，请重试");
        }
        String targetLang = rule.targetLang();
        if (TranslationLanguageSupport.isValidTranslation(targetLang, source, out)) {
            return out;
        }
        String stronger = system + " 重要：上一次输出不符合目标语言要求，本次必须只输出"
                + LanguageOptions.displayName(targetLang) + "，不得输出中文或原样返回待翻译内容。";
        String retry = cleanFence(chat(user, stronger, retryPrompt));
        if (retry.isBlank() || !TranslationLanguageSupport.isValidTranslation(targetLang, source, retry)) {
            throw new BizException("翻译结果语言不符合目标语言（" + LanguageOptions.displayName(targetLang) + "），请重试");
        }
        return retry;
    }

    private static String cleanFence(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            s = nl >= 0 ? s.substring(nl + 1) : s;
            if (s.endsWith("```")) {
                s = s.substring(0, s.length() - 3);
            }
        }
        return s.strip();
    }
}