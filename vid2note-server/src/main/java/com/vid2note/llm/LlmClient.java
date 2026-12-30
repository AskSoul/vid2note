package com.vid2note.llm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.vid2note.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * LLM 适配层：统一走 OpenAI 兼容协议（POST {baseUrl}/chat/completions），
 * 一张协议覆盖 DeepSeek/通义/智谱/Kimi/硅基流动/OpenAI/Ollama（技术文档 §5.4）。
 */
@Service
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    private final RestClient client;
    private final com.fasterxml.jackson.databind.ObjectMapper om;
    /** 2026-12-18：Token 用量记录器（每次成功调用记一行，服务商未报 usage 记作未上报） */
    private final LlmUsageRecorder usageRecorder;

    public LlmClient(@Qualifier("llmRestClient") RestClient client,
                     com.fasterxml.jackson.databind.ObjectMapper om,
                     LlmUsageRecorder usageRecorder) {
        this.client = client;
        this.om = om;
        this.usageRecorder = usageRecorder;
    }

    /**
     * content：String（纯文本，向后兼容）或 OpenAI 兼容 parts 数组（多模态图片，
     * [{type:"text",text:..},{type:"image_url",image_url:{url:"data:..."}}]，AI 助手二期）。
     * #23（2026-11-19）工具循环：assistant 消息可带 toolCalls（OpenAI 格式原样序列化）、
     * 工具结果消息 role=tool + toolCallId；null 字段不序列化（部分网关拒收 null tool_calls）。
     * 字段名必须 snake_case（OpenAI 规范）：camelCase 的 toolCalls/toolCallId 会被网关当未知字段
     * 忽略，round≥2 的请求 tool 消息缺 tool_call_id 直接 422（DeepSeek 实报「missing field
     * `tool_call_id`」，2026-11-21 用户实测；首轮请求不带这些字段所以当初 1 轮测试未暴露）。
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record ChatMessage(
            String role,
            Object content,
            @com.fasterxml.jackson.annotation.JsonProperty("tool_calls") List<Map<String, Object>> toolCalls,
            @com.fasterxml.jackson.annotation.JsonProperty("tool_call_id") String toolCallId) {
        public ChatMessage(String role, Object content) {
            this(role, content, null, null);
        }

        public static ChatMessage system(String c) { return new ChatMessage("system", c); }
        public static ChatMessage user(String c) { return new ChatMessage("user", c); }
        public static ChatMessage assistant(String c) { return new ChatMessage("assistant", c); }
        public static ChatMessage userParts(List<Object> parts) { return new ChatMessage("user", parts); }
        /** 工具循环：assistant 回合携带 tool_calls（OpenAI 格式 [{id,type,function:{name,arguments}}]） */
        public static ChatMessage assistantToolCalls(String content, List<Map<String, Object>> toolCalls) {
            return new ChatMessage("assistant", content, toolCalls, null);
        }
        /** 工具循环：工具结果消息（tool_call_id 关联） */
        public static ChatMessage tool(String toolCallId, String content) {
            return new ChatMessage("tool", content, null, toolCallId);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChatResp(List<Choice> choices, JsonNode usage) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Choice(@com.fasterxml.jackson.annotation.JsonProperty("finish_reason") String finishReason,
                             Message message) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        public record Message(String role, String content) {
        }
    }

    public record LlmTestResult(boolean ok, long latencyMs, String message) {
    }

    /**
     * 带元信息的调用结果（2026-12-07）：
     * 原来的 {@link #chatDirect} 把 finish_reason 只打了日志就丢掉，调用方无从知道
     * 「这段输出是被 max_tokens 掐断的半截」。词块标注就因此静默丢数据（实测 30 句批量
     * 撞 2500 上限后解析出 0 条短语还当成功）。需要判断截断的调用方改用本方法。
     *
     * @param content    首条消息正文（可能为 null）
     * @param finishReason 模型返回的 finish_reason：stop=正常结束 / length=**被 max_tokens 截断** / 其它原样透传
     * @param truncated  便捷判定 = "length".equals(finishReason)
     */
    public record ChatOutcome(String content, String finishReason, boolean truncated) {
    }

    /** 对话补全，返回首条消息内容；正文为空（推理型模型把输出上限全花在思考上，实测 DeepSeek 偶发）时自动重试一次 */
    public String chat(String baseUrl, String apiKey, String model, List<ChatMessage> messages, Integer maxTokens) {
        String first = chatOnce(baseUrl, apiKey, model, messages, maxTokens);
        if (first != null && !first.isBlank()) {
            return first;
        }
        log.warn("LLM 正文为空，自动重试一次: model={}", model);
        String second = chatOnce(baseUrl, apiKey, model, messages, maxTokens);
        return second == null ? "" : second;
    }

    private String chatOnce(String baseUrl, String apiKey, String model, List<ChatMessage> messages, Integer maxTokens) {
        return chatDirect(baseUrl, apiKey, model, messages, maxTokens, false);
    }

    /**
     * 对话补全；thinkingDisabled=true 时请求体带 thinking.type=disabled（火山 doubao-seed 系列关闭深度思考）。
     * 不支持该参数的模型会返回参数错误——由调用方降级重试。
     */
    public String chatDirect(String baseUrl, String apiKey, String model, List<ChatMessage> messages,
                             Integer maxTokens, boolean thinkingDisabled) {
        return chatDetailed(baseUrl, apiKey, model, messages, maxTokens, thinkingDisabled).content();
    }

    /**
     * 同 {@link #chatDirect}，但把 finish_reason 一并返回（2026-12-07）：
     * 调用方需要知道「输出是否被 max_tokens 截断」时用这个（词块标注的截断重试用）。
     */
    public ChatOutcome chatDetailed(String baseUrl, String apiKey, String model, List<ChatMessage> messages,
                                    Integer maxTokens, boolean thinkingDisabled) {
        return chatDetailed(baseUrl, apiKey, model, messages, maxTokens, thinkingDisabled, true);
    }

    /** recordUsage=false 用于连通性测试等探测调用（不计入 Token 用量统计） */
    public ChatOutcome chatDetailed(String baseUrl, String apiKey, String model, List<ChatMessage> messages,
                                    Integer maxTokens, boolean thinkingDisabled, boolean recordUsage) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("temperature", 0.3);
        body.put("stream", false);
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        if (thinkingDisabled) {
            body.put("thinking", java.util.Map.of("type", "disabled"));
        }
        long callStart = System.currentTimeMillis();
        try {
            // 用 exchange 拿原始字节流：部分兼容网关返回 Content-Type: application/octet-stream，
            // 走消息转换器（无论 String 还是 JSON 类型）都会被媒体类型检查拒收
            String raw = client.post()
                    .uri(join(baseUrl, "/chat/completions"))
                    .headers(h -> applyAuth(h, apiKey))
                    .body(body)
                    .exchange((req, res) -> {
                        if (res.getStatusCode().isError()) {
                            String err = new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                            throw new RestClientResponseException("LLM HTTP " + res.getStatusCode().value(),
                                    res.getStatusCode().value(), res.getStatusText(), null, err.getBytes(java.nio.charset.StandardCharsets.UTF_8), null);
                        }
                        return new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    });
            if (raw == null || raw.isBlank()) {
                throw new BizException("LLM 返回为空");
            }
            ChatResp resp;
            try {
                resp = om.readValue(raw, ChatResp.class);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                log.warn("LLM 响应非 OpenAI JSON: {}", snippet(raw));
                throw new BizException("LLM 返回格式异常（Base URL 或模型名是否正确？）: " + snippet(raw));
            }
            if (resp.choices() == null || resp.choices().isEmpty()
                    || resp.choices().get(0).message() == null) {
                throw new BizException("LLM 返回为空: " + snippet(raw));
            }
            String finish = resp.choices().get(0).finishReason();
            boolean truncated = "length".equals(finish);
            if (truncated) {
                // 输出预算耗尽被截断：截断的 JSON 数组/半句话交给调用方解析容错，此处记录便于发现配额过小
                log.warn("LLM 输出被 max_tokens 截断(finish_reason=length): model={}, maxTokens={}", model, maxTokens);
            }
            String content = resp.choices().get(0).message().content();
            log.info("LLM 调用完成: {}ms, 返回 {} 字符, 思考{}", System.currentTimeMillis() - callStart,
                    content == null ? 0 : content.length(), thinkingDisabled ? "关" : "默认");
            if (recordUsage) {
                usageRecorder.record(baseUrl, model, parseUsage(resp.usage()));
            }
            return new ChatOutcome(content, finish, truncated);
        } catch (RestClientResponseException e) {
            log.warn("LLM 调用失败: status={}, body={}", e.getStatusCode(), snippet(e.getResponseBodyAsString()));
            throw new BizException("LLM 调用失败(" + e.getStatusCode().value() + "): " + snippet(e.getResponseBodyAsString()));
        } catch (BizException e) {
            throw e;
        } catch (org.springframework.web.client.ResourceAccessException e) {
            // #37（2026-11-28）：Spring 6.1 起 SimpleClientHttpRequestFactory 请求体恒流式，JDK
            // HttpURLConnection 收到 401+WWW-Authenticate 挑战时抛 "cannot retry due to server
            // authentication, in streaming mode"（流式模式无法重试鉴权），真实状态码与响应体都拿不到
            // ——该文案只在 401 挑战场景出现，等价改写为可读的鉴权失败（保留 401 字样，
            // testByChat 的快速判失败依赖它）。彻底修法=换 JdkClientHttpRequestFactory（无自动
            // 鉴权重试，401 直接回吐响应），如需真实报错体再做。
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("server authentication")) {
                log.warn("LLM 调用鉴权被拒(401, WWW-Authenticate 挑战): {}", snippet(msg));
                throw new BizException("LLM 调用失败(401): 鉴权被拒——Key 无效、过期或无该端点权限");
            }
            throw new BizException("LLM 调用失败: " + e.getClass().getSimpleName() + " " + e.getMessage());
        } catch (Exception e) {
            throw new BizException("LLM 调用失败: " + e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    /** 流式增量回调：type=content（正文）/ reasoning（思考过程，仅思考模型有）/ tool（工具调用中间态描述） */
    public interface StreamDeltaConsumer {
        void accept(String type, String text);
    }

    /** 工具调用请求（#23）：id 关联 tool 结果消息、arguments=模型输出的 JSON 参数串（原样，由调用方解析） */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToolCall(String id, String name, String arguments) {
    }

    /** 流式回合累计结果（#23 工具循环）：toolCalls 非空=模型请求调工具，调用方执行后追加消息继续下一轮。
     *  2026-12-18：usage=服务商本次返回的真实 usage（null=未上报），供 AI 助手对话用量面板使用。 */
    public record StreamTurn(String content, String finishReason, List<ToolCall> toolCalls,
                             LlmUsageRecorder.TokenUsage usage) {
        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }
    }

    /**
     * 流式对话补全（OpenAI 兼容 stream=true，SSE 行协议逐 delta 转发）：
     * reasoning_content 与 content 两类 delta 分别回调（思考模型分层渲染，前端聊天助手用）。
     * extraBody=额外顶层参数（如联网搜索 tools 注入）；连接错误/HTTP 错误抛 BizException，
     * 流中断由 exchange 回调内抛异常传播。maxTokens=null 不传。
     * #23：delta.tool_calls 片段按 index 累积（id/function.name 首片、arguments 跨片拼接），
     * 回合结束返回 StreamTurn（无工具请求时 toolCalls 为空）。
     */
    public StreamTurn streamChat(String baseUrl, String apiKey, String model, List<ChatMessage> messages,
                                 Integer maxTokens, Map<String, Object> extraBody,
                                 StreamDeltaConsumer consumer) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("temperature", 0.3);
        body.put("stream", true);
        // 2026-12-18：OpenAI 兼容协议需显式请求，流末才返回 usage（Token 用量统计依赖）
        body.put("stream_options", java.util.Map.of("include_usage", true));
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        // thinking/联网等顶层参数由调用方按 LlmFlavor 生成后经 extraBody 注入（2026-11-16 二期：flavor 单点分流）
        if (extraBody != null && !extraBody.isEmpty()) {
            body.putAll(extraBody);
        }
        long callStart = System.currentTimeMillis();
        try {
            String[] finish = new String[1];
            LlmUsageRecorder.TokenUsage[] usageAcc = new LlmUsageRecorder.TokenUsage[1];
            StringBuilder contentAcc = new StringBuilder();
            // tool_calls 片段累积：index → [id, name, arguments]
            Map<Integer, String> tcId = new java.util.HashMap<>();
            Map<Integer, String> tcName = new java.util.HashMap<>();
            Map<Integer, StringBuilder> tcArgs = new java.util.HashMap<>();
            client.post()
                    .uri(join(baseUrl, "/chat/completions"))
                    .headers(h -> applyAuth(h, apiKey))
                    .body(body)
                    .exchange((req, res) -> {
                        if (res.getStatusCode().isError()) {
                            String err = new String(res.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                            throw new RestClientResponseException("LLM HTTP " + res.getStatusCode().value(),
                                    res.getStatusCode().value(), res.getStatusText(), null, err.getBytes(java.nio.charset.StandardCharsets.UTF_8), null);
                        }
                        try (BufferedReader reader = new BufferedReader(
                                new java.io.InputStreamReader(res.getBody(), java.nio.charset.StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                line = line.trim();
                                if (!line.startsWith("data:")) {
                                    continue;
                                }
                                String payload = line.substring(5).trim();
                                if (payload.isEmpty()) {
                                    continue;
                                }
                                if ("[DONE]".equals(payload)) {
                                    break;
                                }
                                JsonNode chunk;
                                try {
                                    JsonNode root = om.readTree(payload);
                                    JsonNode uNode = root.path("usage");
                                    if (uNode.isObject()) {
                                        LlmUsageRecorder.TokenUsage parsed = parseUsage(uNode);
                                        if (parsed != null) usageAcc[0] = parsed;
                                    }
                                    chunk = root.path("choices").path(0);
                                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                                    continue; // 非JSON行（部分网关注释/心跳）跳过
                                }
                                String fr = chunk.path("finish_reason").asText("");
                                if (!fr.isEmpty()) {
                                    finish[0] = fr;
                                }
                                JsonNode delta = chunk.path("delta");
                                String reasoning = delta.path("reasoning_content").asText("");
                                if (!reasoning.isEmpty()) {
                                    consumer.accept("reasoning", reasoning);
                                }
                                String content = delta.path("content").asText("");
                                if (!content.isEmpty()) {
                                    contentAcc.append(content);
                                    consumer.accept("content", content);
                                }
                                JsonNode tcs = delta.path("tool_calls");
                                if (tcs.isArray()) {
                                    for (JsonNode tc : tcs) {
                                        int idx = tc.path("index").asInt(tcId.size());
                                        if (tc.hasNonNull("id")) {
                                            tcId.put(idx, tc.path("id").asText());
                                        }
                                        JsonNode fn = tc.path("function");
                                        if (fn.hasNonNull("name") && !fn.path("name").asText().isEmpty()) {
                                            tcName.put(idx, fn.path("name").asText());
                                        }
                                        String argDelta = fn.path("arguments").asText("");
                                        if (!argDelta.isEmpty()) {
                                            tcArgs.computeIfAbsent(idx, k -> new StringBuilder()).append(argDelta);
                                        }
                                    }
                                }
                            }
                        }
                        return null;
                    });
            List<ToolCall> toolCalls = new ArrayList<>();
            List<Integer> idxs = new ArrayList<>(tcId.keySet());
            idxs.sort(Integer::compareTo);
            for (int idx : idxs) {
                toolCalls.add(new ToolCall(tcId.get(idx), tcName.get(idx),
                        tcArgs.containsKey(idx) ? tcArgs.get(idx).toString() : ""));
            }
            log.info("LLM 流式调用完成: {}ms, model={}, finish={}, tools={}", System.currentTimeMillis() - callStart,
                    model, finish[0], toolCalls.size());
            usageRecorder.record(baseUrl, model, usageAcc[0]);
            return new StreamTurn(contentAcc.toString(), finish[0], toolCalls, usageAcc[0]);
        } catch (RestClientResponseException e) {
            log.warn("LLM 流式调用失败: status={}, body={}", e.getStatusCode(), snippet(e.getResponseBodyAsString()));
            throw new BizException("LLM 调用失败(" + e.getStatusCode().value() + "): " + snippet(e.getResponseBodyAsString()));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // IOException（含流中断）与包装异常统一收敛：exchange 内消费流时 IO 错误会被包在包装器里
            Throwable t = e;
            while (t.getCause() != null && !(t instanceof BizException)) {
                t = t.getCause();
            }
            throw new BizException("LLM 调用失败: " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
    }

    /**
     * 测试连通性：以 1 token 补全探测为唯一判定（#37，2026-11-27）。
     * 曾以 GET /models 为第一判定（401/403 直接判失败、200 直接判成功），但方舟订阅网关
     * 对 /models 行为各异会双向撒谎：plan/v3 对有效 Key 恒 401（假阴性，冤枉真能用的
     * 配置 1061/1071）、coding/v3 对任何 Key 恒 200 连订阅过期也放行（假阳性）——
     * /models 的 200 与 401 都不可信，捷径撤销。chat 失败的报错即真实失败原因。
     * 代价：单次测试 ~0.6s→1~3s（testByChat 内部已带 thinking-disabled 快路径
     * + 401/403 快速判失败，不会把真坏 Key 误报成功）。
     */
    public LlmTestResult test(String baseUrl, String apiKey, String model) {
        long start = System.currentTimeMillis();
        return testByChat(baseUrl, apiKey, model, start);
    }

    private LlmTestResult testByChat(String baseUrl, String apiKey, String model, long start) {
        // 思考模型（doubao-seed/Coding Plan 网关等）即使 max_tokens=1 也要等推理完才返回，
        // 实测 3~24s 波动；先带 thinking disabled 探测（与总结开关同一参数），
        // 模型不支持该参数报错时回退默认模式再试一次；鉴权错误无需重试直接判失败。
        try {
            chatDetailed(baseUrl, apiKey, model, List.of(ChatMessage.user("ping")), 1, true, false);
            return new LlmTestResult(true, System.currentTimeMillis() - start, "连通正常（补全接口）");
        } catch (BizException e) {
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("401") || msg.contains("403")) {
                return fail(start, msg);
            }
        } catch (Exception ignored) {
        }
        try {
            chatDetailed(baseUrl, apiKey, model, List.of(ChatMessage.user("ping")), 1, false, false);
            return new LlmTestResult(true, System.currentTimeMillis() - start, "连通正常（补全接口）");
        } catch (BizException e) {
            return fail(start, e.getMessage());
        } catch (Exception e) {
            return fail(start, rootMessage(e));
        }
    }

    private static LlmTestResult fail(long start, String msg) {
        return new LlmTestResult(false, System.currentTimeMillis() - start, msg);
    }

    /** 解析 OpenAI 兼容 usage 对象：总/输入/输出/缓存命中（DeepSeek prompt_cache_hit_tokens、OpenAI prompt_tokens_details.cached_tokens） */
    private static LlmUsageRecorder.TokenUsage parseUsage(JsonNode u) {
        if (u == null || !u.isObject()) return null;
        long prompt = u.path("prompt_tokens").asLong(0);
        long completion = u.path("completion_tokens").asLong(0);
        long total = u.path("total_tokens").asLong(0);
        long cache = u.path("prompt_cache_hit_tokens").asLong(0);
        if (cache == 0 && u.path("prompt_tokens_details").isObject()) {
            cache = u.path("prompt_tokens_details").path("cached_tokens").asLong(0);
        }
        if (cache == 0) cache = u.path("cache_read_input_tokens").asLong(0);
        if (total == 0) total = prompt + completion;
        if (prompt == 0 && completion == 0 && total == 0 && cache == 0) return null;
        return new LlmUsageRecorder.TokenUsage(prompt, completion, cache, total);
    }

    private static void applyAuth(org.springframework.http.HttpHeaders h, String apiKey) {
        if (apiKey != null && !apiKey.isBlank()) {
            h.setBearerAuth(apiKey);
        }
    }

    private static String join(String base, String path) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return b + path;
    }

    private static String snippet(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replaceAll("\\s+", " ");
        return clean.length() > 300 ? clean.substring(0, 300) + "…" : clean;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
    }
}
