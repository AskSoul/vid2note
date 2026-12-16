package com.vid2note.learn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.learn.dto.DictVO;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * 语言学习模式查词：按用户设置路由到 查词来源。
 * - llm（默认）：启用中的大模型供应商，提示词约束输出词典结构 JSON（音标/词性释义/网络释义/例句）；
 * - youdao：有道智云文本翻译 API（v3 签名），单词场景附带 basic.explains 词典释义；
 * - baidu：百度翻译开放平台通用翻译 API（MD5 签名）。
 */
@Service
public class DictService {

    private static final Logger log = LoggerFactory.getLogger(DictService.class);

    private static final String SYSTEM_PROMPT = """
            你是一部权威的英汉词典。对用户给出的英文单词或短语本身进行释义——词条对象永远是查询词自己：\
            上下文句子只用于把该词自己的众多义项按语境相关度排序，绝不能因此改变词条对象，\
            也不能把查询词解读为上下文里的其他概念（例如查询 system 时，即使上下文提到 dopamine，\
            词条也必须是 system 自己的音标与释义）；\
            lemma 只做形态还原（复数/时态/比较级等屈折变化，如 systems→system、studying→study），\
            严禁写成语义关联词，查询词已是词典原形时 lemma 与 word 相同。\
            输出严格的 JSON，禁止输出 JSON 以外的任何文字（包括 markdown 代码块围栏），格式：
            {"word":"查询词原样","lemma":"词典原形（查询词已是原形则与 word 相同）",\
            "uk":"英式音标（不含斜杠，无则空串）","us":"美式音标（不含斜杠，无则空串）",\
            "senses":[{"pos":"词性缩写如 n./v./adj.","def":"中文释义，多个义项用中文分号分隔"}],\
            "web":[{"key":"常见搭配或短语","def":"中文解释"}],\
            "example":{"en":"一个常见用法的英文例句","zh":"例句的中文翻译"}}
            要求：senses 按常用度排序（提供上下文时最贴合该语境的义项排第一），最多 6 条；web 最多 3 条，可为空数组；\
            example 只给一条；释义风格参考牛津高阶双解的简洁措辞。""";

    /** 日语查词提示词（#38 日语试点）：reading=平假名读音，落 DictVO.uk 供前端按「读音」展示 */
    private static final String SYSTEM_PROMPT_JA = """
            你是一部权威的日汉词典。对用户给出的日语词或短语本身进行释义——词条对象永远是查询词自己：\
            上下文句子只用于把该词自己的众多义项按语境相关度排序，绝不能因此改变词条对象。\
            lemma 只做词形还原（食べました→食べる、勉強して→勉強する），严禁写成语义关联词；\
            查询词已是词典形时 lemma 与 word 相同。\
            输出严格的 JSON，禁止输出 JSON 以外的任何文字（包括 markdown 代码块围栏），格式：
            {"word":"查询词原样","lemma":"词典形","reading":"平假名读音（不要片假名/罗马字）",\
            "senses":[{"pos":"名詞/動詞/形容詞/副詞/助詞","def":"简体中文释义，多个义项用中文分号分隔"}],\
            "web":[{"key":"常见搭配或短语","def":"中文解释"}],\
            "example":{"ja":"一个常见用法的日语例句","zh":"例句的中文翻译"}}
            要求：senses 按常用度排序（提供上下文时最贴合该语境的义项排第一），最多 6 条；web 最多 3 条，可为空数组；\
            example 只给一条；释义用简洁的现代汉语。""";

    /** 每用户查词频率上限（防滥用/防脚本刷 LLM 计费）：60 秒内最多 30 次 */
    private static final int MAX_PER_MINUTE = 30;
    private final java.util.concurrent.ConcurrentHashMap<Long, java.util.ArrayDeque<Long>> rateBuckets =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final SettingsService settingsService;
    private final ProviderService providerService;
    private final LlmClient llmClient;
    private final SecretCrypto crypto;
    private final RestClient dictRestClient;
    private final ObjectMapper om;
    private final VocabService vocabService;
    private final DictLibraryService dictLibraryService;
    private final com.vid2note.llm.LlmQuotaService llmQuotaService;

    public DictService(SettingsService settingsService, ProviderService providerService, LlmClient llmClient,
                       SecretCrypto crypto, RestClient dictRestClient, ObjectMapper om, VocabService vocabService,
                       DictLibraryService dictLibraryService, com.vid2note.llm.LlmQuotaService llmQuotaService) {
        this.settingsService = settingsService;
        this.providerService = providerService;
        this.llmClient = llmClient;
        this.crypto = crypto;
        this.dictRestClient = dictRestClient;
        this.om = om;
        this.vocabService = vocabService;
        this.dictLibraryService = dictLibraryService;
        this.llmQuotaService = llmQuotaService;
    }

    public DictVO lookup(long userId, String word, String context, Long taskId, String lang) {
        String w = word == null ? "" : word.trim();
        if (w.isEmpty()) {
            throw new BizException("查询词为空");
        }
        if (w.length() > 64) {
            throw new BizException("查询词过长");
        }
        // #38 日语试点：任务语言 ja 时汉字词也按日语路由（中文任务不传 lang，纯汉字词仍走英文链路）；
        // 未传 lang 时只看假名，避免把中文词误判成日语。拉丁词（AI/IT）始终走英文词典。
        boolean ja = "ja".equals(lang) ? JaText.containsJapanese(w) : JaText.containsKana(w);
        // ① 词典库（默认词典 → 启用的备用词典依次）：本地毫秒级、释义固定
        DictLibraryService.LookupHit hit = dictLibraryService.lookupWithMeta(userId, w);
        if (hit != null) {
            // 音标自愈：ECDICT 只有英式音标且部分词条无音标——缺英/美音标时后台 LLM 补齐写回词典索引，
            // 本次先返回已有内容，同一词再查即齐全（日语词条不适用）
            DictVO vo = hit.vo();
            if (!ja && (vo.uk().isBlank() || vo.us().isBlank())) {
                dictLibraryService.enqueuePhoneticEnrichment(userId, hit.dbPath(), hit.servedWord());
            }
            return vo;
        }
        // ② 视频预生成词汇表（VocabStep 产物，词典未覆盖的词由大模型补齐生成）
        if (taskId != null) {
            DictVO cached = vocabService.lookupCached(taskId, w);
            if (cached != null) {
                return cached;
            }
        }
        // ③ 查词接口（大模型 AI 词典 / 有道 / 百度）
        checkRate(userId);
        UserSetting s = settingsService.loadSetting(userId);
        String provider = s == null || s.getDictProvider() == null || s.getDictProvider().isBlank()
                ? "llm" : s.getDictProvider();
        if (ja) {
            // 有道/百度是 auto→zh 通用翻译，可处理日语源；默认 llm 走日汉词典提示词
            return switch (provider) {
                case "youdao" -> lookupYoudao(userId, s, w);
                case "baidu" -> lookupBaidu(userId, s, w);
                default -> lookupLlmJa(userId, w, context);
            };
        }
        return switch (provider) {
            case "youdao" -> lookupYoudao(userId, s, w);
            case "baidu" -> lookupBaidu(userId, s, w);
            default -> lookupLlm(userId, w, context);
        };
    }

    // ---------- 大模型词典（默认） ----------

    private DictVO lookupLlm(long userId, String word, String context) {
        llmQuotaService.check(userId); // 买家 LLM 查词兜底计入日限额（词典库/词汇表路径零成本不经过这里）
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        if (p == null) {
            throw new BizException("尚未启用大模型供应商，AI 查词不可用（可在 设置 → 查词/翻译 切换有道/百度）");
        }
        UserSetting setting = settingsService.loadSetting(userId);
        boolean noThinking = setting != null && setting.getLlmNoThinking() != null && setting.getLlmNoThinking() == 1;
        String userMsg = context == null || context.isBlank()
                ? word
                : word + "\n（上下文句子：" + context.trim() + "）";
        String content = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(),
                List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT), LlmClient.ChatMessage.user(userMsg)),
                900, noThinking);
        JsonNode n = parseDictJson(content);
        // 词条对象错位校验：模型把查询词替换/联想成上下文其他概念（如 system 查出 dopamine）时，
        // 去掉上下文重查一次——无上下文的词典查询不会跑偏
        String returned = n.path("word").asText("").trim();
        if (!sameHeadword(returned, word) && context != null && !context.isBlank()) {
            log.warn("AI 查词词条对象错位: 查询={}, 模型返回={}, 去上下文重试", word, returned);
            String retry = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(),
                    List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT), LlmClient.ChatMessage.user(word)),
                    900, noThinking);
            n = parseDictJson(retry);
        }
        return buildLlmDict(word, n, p.getModel(), false);
    }

    // ---------- 大模型日语词典（#38 日语试点） ----------

    private DictVO lookupLlmJa(long userId, String word, String context) {
        llmQuotaService.check(userId);
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        if (p == null) {
            throw new BizException("尚未启用大模型供应商，AI 查词不可用（可在 设置 → 查词/翻译 切换有道/百度）");
        }
        UserSetting setting = settingsService.loadSetting(userId);
        boolean noThinking = setting != null && setting.getLlmNoThinking() != null && setting.getLlmNoThinking() == 1;
        String userMsg = context == null || context.isBlank()
                ? word
                : word + "\n（上下文句子：" + context.trim() + "）";
        String content = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(),
                List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT_JA), LlmClient.ChatMessage.user(userMsg)),
                900, noThinking);
        JsonNode n = parseDictJson(content);
        // 词条对象错位校验：模型把查询词联想成上下文里的其他概念时，去上下文重查一次
        String returned = n.path("word").asText("").trim();
        if (!sameHeadwordJa(returned, word) && context != null && !context.isBlank()) {
            log.warn("AI 日语查词词条对象错位: 查询={}, 模型返回={}, 去上下文重试", word, returned);
            String retry = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(),
                    List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT_JA), LlmClient.ChatMessage.user(word)),
                    900, noThinking);
            n = parseDictJson(retry);
        }
        return buildLlmDict(word, n, p.getModel(), true);
    }

    /** 日语词条对象一致性：原文相同，或词典形相同（食べました vs 食べる） */
    private static boolean sameHeadwordJa(String a, String b) {
        String x = JaText.normalize(a);
        String y = JaText.normalize(b);
        if (x.isEmpty() || y.isEmpty()) {
            return true;
        }
        return x.equals(y) || JaText.baseOf(a).equals(JaText.baseOf(b));
    }

    /** 词条对象一致性：归一化后相同或互为词头前缀（屈折变形）即视为同词 */
    private static boolean sameHeadword(String a, String b) {
        String x = a == null ? "" : a.toLowerCase().replaceAll("[^a-z0-9' -]", "");
        String y = b == null ? "" : b.toLowerCase().replaceAll("[^a-z0-9' -]", "");
        if (x.isEmpty() || y.isEmpty()) {
            return true; // 模型没回 word 字段时不判错位
        }
        return x.equals(y) || x.startsWith(y) || y.startsWith(x);
    }

    /** 模型输出容错解析：剥代码围栏，取首个 { 到最后一个 } 之间的 JSON */
    private JsonNode parseDictJson(String content) {
        String json = content == null ? "" : content.trim();
        int l = json.indexOf('{');
        int r = json.lastIndexOf('}');
        if (l < 0 || r <= l) {
            throw new BizException("AI 查词返回格式异常：" + snippet(content));
        }
        try {
            return om.readTree(json.substring(l, r + 1));
        } catch (Exception e) {
            log.warn("AI 查词 JSON 解析失败: {}", snippet(content));
            throw new BizException("AI 查词返回解析失败，请重试");
        }
    }

    private DictVO buildLlmDict(String word, JsonNode n, String source, boolean ja) {
        List<DictVO.Sense> senses = new ArrayList<>();
        JsonNode arr = n.path("senses");
        if (arr.isArray()) {
            for (JsonNode s : arr) {
                String def = s.path("def").asText("").trim();
                if (!def.isEmpty() && senses.size() < 8) {
                    senses.add(new DictVO.Sense(s.path("pos").asText("").trim(), def));
                }
            }
        }
        List<DictVO.WebSense> web = new ArrayList<>();
        JsonNode webArr = n.path("web");
        if (webArr.isArray()) {
            for (JsonNode s : webArr) {
                // 兼容 {"key","def"} 与 {"key","value":[...]} 两种形态
                String key = s.path("key").asText("").trim();
                String def = s.path("def").asText("").trim();
                if (def.isEmpty() && s.path("value").isArray() && !s.path("value").isEmpty()) {
                    def = s.path("value").get(0).asText("").trim();
                }
                if (!key.isEmpty() && web.size() < 4) {
                    web.add(new DictVO.WebSense(key, def));
                }
            }
        }
        DictVO.Example example = null;
        JsonNode ex = n.path("example");
        if (ex.isObject() && !ex.path("en").asText("").isBlank()) {
            example = new DictVO.Example(ex.path("en").asText("").trim(), ex.path("zh").asText("").trim());
        } else if (ex.isObject() && !ex.path("ja").asText("").isBlank()) {
            // 日语例句：DictVO.Example.en 字段承载「源语言例句」（字段名是历史口径，不新增 DTO 字段）
            example = new DictVO.Example(ex.path("ja").asText("").trim(), ex.path("zh").asText("").trim());
        }
        if (senses.isEmpty()) {
            throw new BizException("AI 查词未返回释义");
        }
        String lemma = n.path("lemma").asText("").trim();
        String uk = ja ? n.path("reading").asText("").trim() : n.path("uk").asText("").trim();
        if (ja && uk.isEmpty()) {
            uk = n.path("uk").asText("").trim(); // 模型把读音写在 uk 时兜底
        }
        String us = ja ? "" : n.path("us").asText("").trim();
        return new DictVO("llm", word, lemma.equals(word) ? "" : lemma,
                uk, us, senses, web, example, List.of(), source);
    }

    // ---------- 有道智云 ----------

    private DictVO lookupYoudao(long userId, UserSetting s, String word) {
        String appKey = s == null ? null : s.getDictYoudaoKey();
        String secret = s == null ? null : crypto.decrypt(s.getDictYoudaoSecretEnc());
        if (appKey == null || appKey.isBlank() || secret == null || secret.isBlank()) {
            throw new BizException("有道智云尚未配置完整（应用 ID + 应用密钥），请到 设置 → 查词/翻译 填写");
        }
        String salt = String.valueOf(System.currentTimeMillis());
        String curtime = String.valueOf(System.currentTimeMillis() / 1000);
        String sign = sha256(appKey + truncateInput(word) + salt + curtime + secret);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("q", word);
        form.add("from", "auto");
        form.add("to", "zh-CHS");
        form.add("appKey", appKey);
        form.add("salt", salt);
        form.add("sign", sign);
        form.add("signType", "v3");
        form.add("curtime", curtime);
        String body = postForm("https://openapi.youdao.com/api", form, "有道");
        JsonNode n = readJson(body, "有道");
        String code = n.path("errorCode").asText("");
        if (!"0".equals(code)) {
            log.warn("有道查词失败: errorCode={}, word={}", code, word);
            throw new BizException("有道查词失败（errorCode=" + code + "），请检查应用 ID/密钥或套餐额度");
        }
        List<DictVO.Sense> senses = new ArrayList<>();
        JsonNode basic = n.path("basic");
        if (basic.isObject() && basic.path("explains").isArray()) {
            for (JsonNode e : basic.path("explains")) {
                senses.add(splitPos(e.asText("")));
            }
        }
        if (senses.isEmpty() && n.path("translation").isArray()) {
            for (JsonNode e : n.path("translation")) {
                senses.add(new DictVO.Sense("", e.asText("")));
            }
        }
        List<DictVO.WebSense> web = new ArrayList<>();
        if (n.path("web").isArray()) {
            for (JsonNode e : n.path("web")) {
                String key = e.path("key").asText("").trim();
                JsonNode vals = e.path("value");
                String def = vals.isArray() && !vals.isEmpty() ? vals.get(0).asText("") : "";
                if (!key.isEmpty() && web.size() < 3) {
                    web.add(new DictVO.WebSense(key, def.trim()));
                }
            }
        }
        if (senses.isEmpty()) {
            throw new BizException("有道未返回释义（该词可能超出词典范围）");
        }
        return new DictVO("youdao", word, "",
                basic.path("uk-phonetic").asText("").trim(), basic.path("us-phonetic").asText("").trim(),
                senses, web, null, List.of(), "有道智云");
    }

    // ---------- 百度翻译 ----------

    private DictVO lookupBaidu(long userId, UserSetting s, String word) {
        String appid = s == null ? null : s.getDictBaiduAppid();
        String secret = s == null ? null : crypto.decrypt(s.getDictBaiduSecretEnc());
        if (appid == null || appid.isBlank() || secret == null || secret.isBlank()) {
            throw new BizException("百度翻译尚未配置完整（APP ID + 密钥），请到 设置 → 查词/翻译 填写");
        }
        String salt = String.valueOf(System.currentTimeMillis());
        String sign = md5(appid + word + salt + secret);
        String uri = UriComponentsBuilder
                .fromHttpUrl("https://fanyi-api.baidu.com/api/trans/vip/translate")
                .queryParam("q", word)
                .queryParam("from", "auto")
                .queryParam("to", "zh")
                .queryParam("appid", appid)
                .queryParam("salt", salt)
                .queryParam("sign", sign)
                .build()
                .encode()
                .toUriString();
        String body;
        try {
            body = dictRestClient.get().uri(java.net.URI.create(uri)).retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            log.warn("百度查词 HTTP 失败: status={}, body={}", e.getStatusCode(), snippet(e.getResponseBodyAsString()));
            throw new BizException("百度查词失败（HTTP " + e.getStatusCode().value() + "）");
        } catch (Exception e) {
            throw new BizException("百度查词网络异常: " + e.getClass().getSimpleName());
        }
        JsonNode n = readJson(body, "百度");
        if (n.has("error_code")) {
            log.warn("百度查词失败: error_code={}, word={}", n.path("error_code").asText(), word);
            throw new BizException("百度查词失败（" + n.path("error_code").asText() + " "
                    + n.path("error_msg").asText("") + "），请检查 APP ID/密钥或认证状态");
        }
        List<DictVO.Sense> senses = new ArrayList<>();
        if (n.path("trans_result").isArray()) {
            for (JsonNode e : n.path("trans_result")) {
                String dst = e.path("dst").asText("").trim();
                if (!dst.isEmpty()) {
                    senses.add(splitPos(dst));
                }
            }
        }
        if (senses.isEmpty()) {
            throw new BizException("百度未返回释义");
        }
        return new DictVO("baidu", word, "", "", "", senses, List.of(), null, List.of(), "百度翻译");
    }

    // ---------- 工具 ----------

    private void checkRate(long userId) {
        long now = System.currentTimeMillis();
        java.util.ArrayDeque<Long> q = rateBuckets.computeIfAbsent(userId, k -> new java.util.ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > 60_000) {
                q.pollFirst();
            }
            if (q.size() >= MAX_PER_MINUTE) {
                throw new BizException("查词太频繁，请稍后再试");
            }
            q.addLast(now);
        }
    }

    /** 有道 v3 签名的输入截断：长度 >20 时取前 10 + 总长 + 后 10 */
    private static String truncateInput(String q) {
        if (q.length() <= 20) {
            return q;
        }
        return q.substring(0, 10) + q.length() + q.substring(q.length() - 10);
    }

    private String postForm(String url, MultiValueMap<String, String> form, String platform) {
        try {
            return dictRestClient.post().uri(url)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            log.warn("{}查词 HTTP 失败: status={}, body={}", platform, e.getStatusCode(), snippet(e.getResponseBodyAsString()));
            throw new BizException(platform + "查词失败（HTTP " + e.getStatusCode().value() + "）");
        } catch (Exception e) {
            throw new BizException(platform + "查词网络异常: " + e.getClass().getSimpleName());
        }
    }

    private JsonNode readJson(String body, String platform) {
        if (body == null || body.isBlank()) {
            throw new BizException(platform + "返回为空");
        }
        try {
            return om.readTree(body);
        } catch (Exception e) {
            throw new BizException(platform + "返回格式异常: " + snippet(body));
        }
    }

    /** 平台释义行形如 "n. 意思" / "v. 表示"：首个 "x." 前缀拆成词性 + 释义 */
    private static DictVO.Sense splitPos(String line) {
        String t = line.trim();
        if (t.length() > 2 && t.charAt(1) == '.' && Character.isLetter(t.charAt(0))) {
            return new DictVO.Sense(t.substring(0, 2), t.substring(2).trim());
        }
        return new DictVO.Sense("", t);
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new BizException("签名计算失败");
        }
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new BizException("签名计算失败");
        }
    }

    private static String snippet(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replaceAll("\\s+", " ");
        return clean.length() > 120 ? clean.substring(0, 120) + "…" : clean;
    }
}
