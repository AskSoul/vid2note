package com.vid2note.task;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.vid2note.asr.Cue;
import com.vid2note.common.exception.BizException;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 难度 AI 精判（#16B 2026-11-17，上架前人工触发）：把总结/文稿抽样交 LLM 四维判读
 * （vocab 词汇 / syntax 句法 / discourse 语流 / schema 图式与背景知识门槛），
 * 输出综合级 + 四维子分 + 一句话理由，落 video_task.ai_level / ai_level_metrics。
 * C 端展示仍用离线级（lang_level），本结果仅管理端可见；有成本，仅显式触发不自动跑。
 * 卡片=平台卡（user_id=0 KIND_LLM，精选素材判读是平台语义）回退调用者启用卡。
 */
@Service
public class LevelAiService {

    private static final Logger log = LoggerFactory.getLogger(LevelAiService.class);

    /** 单维度等级白名单（六字段都必须是其中之一） */
    private static final Set<String> LEVEL_SET = Set.of(LevelService.LEVELS);

    private static final String SYSTEM_PROMPT = """
            你是英语听力素材难度分析师。基于给出的素材总结与文稿抽样，按 CEFR 四维判读素材难度：\
            vocab=词汇难度（生词密度/术语量）、syntax=句法复杂度（句长/从句嵌套）、\
            discourse=语流听感（语速/连读弱读/口音/填充词密度）、schema=图式与背景知识门槛（行话/文化引用/专业内容）。\
            注意：你只能看到转写文本与行首【mm:ss】时间标记——语速可按相邻行时间差估算、填充词密度可直接统计，\
            但连读/弱读/口音等纯音频特征无法从文本判读，discourse 维度按「基于转写推断」给分，宁可保守不要编造。\
            输出严格 JSON，禁止输出 JSON 以外的任何文字（包括 markdown 围栏）：\
            {"overall":"B2","vocab":"B2","syntax":"B1","discourse":"C1","schema":"B2","reason":"一句话综合理由（中文，40 字内）"}\
            五个等级字段取值仅限 A1/A2/B1/B2/C1/C2；overall=四维综合权衡后的等级。""";

    /** 文稿抽样（#28① 2026-11-19）：头/中/尾各 60 cue——旧版只有头+中，3h 级素材尾部完全不可见；
     *  短视频（≤180 cue）直接全量（三段会重叠）。行加【mm:ss】前缀（#28②）：模型至少可按行间
     *  时间差估语速（纯文本四维里 discourse 实际不可判），格式与 AI 助手 get_transcript 工具对齐 */
    private static final int SAMPLE_HEAD = 60;
    private static final int SAMPLE_MID = 60;
    private static final int SAMPLE_TAIL = 60;
    private static final int MAX_SUMMARY_CHARS = 2500;
    private static final int MAX_TRANSCRIPT_CHARS = 8000;
    /** 总结超预算时的省略标记（嵌在头/尾窗之间，提示模型中间有省略） */
    private static final String SUMMARY_GAP = "\n…（中间省略）…\n";

    private final VideoTaskMapper taskMapper;
    private final TaskArtifactMapper artifactMapper;
    private final ProviderService providerService;
    private final LlmClient llmClient;
    private final ObjectMapper om;

    public LevelAiService(VideoTaskMapper taskMapper, TaskArtifactMapper artifactMapper,
                          ProviderService providerService, LlmClient llmClient, ObjectMapper om) {
        this.taskMapper = taskMapper;
        this.artifactMapper = artifactMapper;
        this.providerService = providerService;
        this.llmClient = llmClient;
        this.om = om;
    }

    /** 判读结果（管理端弹窗直接展示） */
    public record JudgeResult(String overall, String vocab, String syntax, String discourse,
                              String schema, String reason) {
    }

    /** 批量判读单条结果：ok=false 时 error=失败原因（业务错逐条捕获，不影响其余） */
    public Map<String, Object> judgeOneResult(long callerUserId, long taskId) {
        try {
            JudgeResult r = judge(callerUserId, taskId);
            return Map.of("taskId", taskId, "ok", true, "overall", r.overall());
        } catch (Exception e) { /* 失败已包装为 ok=false 错误返回 */
            String msg = String.valueOf(e.getMessage());
            return Map.of("taskId", taskId, "ok", false, "error", msg.length() > 200 ? msg.substring(0, 200) : msg);
        }
    }

    /**
     * 批量 AI 判读（#28③ 2026-11-19，上架候选一键判读）：并发 2 限速防打爆供应商卡，
     * 单批 ≤200 个（单次判读 ~3-4k token，全库候选一遍几块钱量级）；结果按入参顺序返回。
     */
    public List<Map<String, Object>> judgeBatch(long callerUserId, List<Long> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return List.of();
        }
        if (taskIds.size() > 200) {
            throw BizException.badRequest("单批最多 200 个任务，请分批");
        }
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "level-ai-batch");
            t.setDaemon(true);
            return t;
        });
        try {
            List<java.util.concurrent.Callable<Map<String, Object>>> calls = new ArrayList<>();
            for (long id : taskIds) {
                long tid = id;
                calls.add(() -> judgeOneResult(callerUserId, tid));
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (java.util.concurrent.Future<Map<String, Object>> f : pool.invokeAll(calls)) {
                out.add(f.get());
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BizException.badRequest("批量判读被中断");
        } catch (Exception e) {
            throw BizException.badRequest("批量判读失败：" + e.getMessage());
        } finally {
            pool.shutdown();
        }
    }

    /** 四维判读并落库（幂等可重复触发覆盖）；taskId 不存在/已删除/无文稿报业务错 */
    public JudgeResult judge(long callerUserId, long taskId) throws IOException {
        VideoTask task = taskMapper.selectById(taskId);
        if (task == null || TaskStatus.DELETED.equals(task.getStatus())) {
            throw BizException.badRequest("任务不存在");
        }
        String cuesPath = artifactPath(taskId, TaskArtifact.CUES);
        if (cuesPath == null || !Files.exists(Path.of(cuesPath))) {
            throw BizException.badRequest("该任务没有文稿，无法判读");
        }
        List<Cue> cues = om.readValue(Path.of(cuesPath).toFile(), new TypeReference<List<Cue>>() {
        });
        if (cues.isEmpty()) {
            throw BizException.badRequest("该任务文稿为空，无法判读");
        }

        // 卡片：平台卡优先，回退调用者启用卡（都不配=无法判读，明确报错不哑跑）
        UserProvider p = providerService.active(ProviderService.PLATFORM_USER_ID, ProviderService.KIND_LLM);
        if (p == null) {
            p = providerService.active(callerUserId, ProviderService.KIND_LLM);
        }
        if (p == null) {
            throw BizException.badRequest("未配置启用中的大模型供应商（平台卡或个人卡任一即可），无法 AI 判读");
        }
        String apiKey = providerService.decryptKey(p);

        String userMsg = buildUserMsg(taskId, cues);
        long t0 = System.currentTimeMillis();
        String raw = llmClient.chat(p.getBaseUrl(), apiKey, p.getModel(),
                List.of(LlmClient.ChatMessage.system(SYSTEM_PROMPT), LlmClient.ChatMessage.user(userMsg)), 1000);
        log.info("难度 AI 精判完成: taskId={}, model={}, elapsedMs={}", taskId, p.getModel(),
                System.currentTimeMillis() - t0);

        JudgeResult r = parse(raw);
        // #28④（2026-11-19）：落库时记当日离线级对照值——验证集标定（#25）与两套口径偏差演化回溯用
        Map<String, Object> metrics = new java.util.LinkedHashMap<>();
        metrics.put("vocab", r.vocab());
        metrics.put("syntax", r.syntax());
        metrics.put("discourse", r.discourse());
        metrics.put("schema", r.schema());
        metrics.put("reason", r.reason());
        metrics.put("offlineLevel", task.getLangLevel());
        metrics.put("model", p.getModel());
        String metricsJson;
        try {
            metricsJson = om.writeValueAsString(metrics);
        } catch (Exception e) { log.debug("序列化判读指标失败，按空指标处理: {}", e.getClass().getSimpleName());
            metricsJson = null;
        }
        VideoTask upd = new VideoTask();
        upd.setId(taskId);
        upd.setAiLevel(r.overall());
        upd.setAiLevelMetrics(metricsJson);
        taskMapper.updateById(upd);
        return r;
    }

    /**
     * 总结窗口：≤预算原样返回；超预算按头 70%+尾 30% 截断（2026-11-19，与 AI 助手文稿注入 3h 级头尾口径一致）——
     * 旧版硬截前 2500 字符会把超长视频（如 988409 总结 26.7k 字符）的片尾段结论整体截掉，模型只见开头 9%。
     */
    private static String summaryWindow(String summary, int budget) {
        if (summary.length() <= budget) {
            return summary;
        }
        int head = (int) (budget * 0.7);
        int tail = budget - head - SUMMARY_GAP.length();
        if (tail <= 0) {
            return summary.substring(0, budget);
        }
        return summary.substring(0, head) + SUMMARY_GAP + summary.substring(summary.length() - tail);
    }

    /** 用户消息：总结（有则附，超预算头 70%+尾 30% 窗口）+ 文稿抽样（#28① 头/中/尾各 60 cue，短视频全量；行带【mm:ss】前缀） */
    private String buildUserMsg(long taskId, List<Cue> cues) {
        StringBuilder sb = new StringBuilder();
        String summary = artifactText(taskId, TaskArtifact.SUMMARY);
        if (summary != null && !summary.isBlank()) {
            sb.append("【素材总结】\n").append(summaryWindow(summary, MAX_SUMMARY_CHARS)).append('\n');
        }
        sb.append("【文稿抽样】\n");
        List<Cue> sample = new ArrayList<>();
        int n = cues.size();
        if (n <= SAMPLE_HEAD + SAMPLE_MID + SAMPLE_TAIL) {
            sample.addAll(cues); // 短视频全量（三段会重叠，字符预算仍封顶）
        } else {
            sample.addAll(cues.subList(0, SAMPLE_HEAD));
            int mid = (n - SAMPLE_MID) / 2;
            sample.addAll(cues.subList(mid, mid + SAMPLE_MID));
            sample.addAll(cues.subList(n - SAMPLE_TAIL, n));
        }
        int budget = MAX_TRANSCRIPT_CHARS;
        for (Cue c : sample) {
            String line = c.t() == null ? "" : c.t().trim();
            if (line.isEmpty()) {
                continue;
            }
            String text = "【" + fmtTs(c.s()) + "】" + line;
            if (text.length() > budget) {
                break;
            }
            budget -= text.length() + 1;
            sb.append(text).append('\n');
        }
        sb.append("\n请按系统要求输出 JSON。");
        return sb.toString();
    }

    /** 秒 → m:ss（长视频分钟数不封顶：3.4h=205:xx） */
    static String fmtTs(double sec) {
        long s = Math.max(0, Math.round(sec));
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    /** 容错解析：剥围栏取首个 { 到末个 }，校验五级字段白名单（overall 缺失取四维最高档兜底） */
    private JudgeResult parse(String raw) {
        String json = raw == null ? "" : raw.trim();
        int l = json.indexOf('{');
        int r = json.lastIndexOf('}');
        if (l < 0 || r <= l) {
            throw BizException.badRequest("AI 返回无法解析（非 JSON），请重试");
        }
        try {
            JsonNode n = om.readTree(json.substring(l, r + 1));
            String overall = norm(n.path("overall").asText(""));
            String vocab = norm(n.path("vocab").asText(""));
            String syntax = norm(n.path("syntax").asText(""));
            String discourse = norm(n.path("discourse").asText(""));
            String schema = norm(n.path("schema").asText(""));
            String reason = n.path("reason").asText("").trim();
            if (vocab.isEmpty() || syntax.isEmpty() || discourse.isEmpty() || schema.isEmpty()) {
                throw BizException.badRequest("AI 返回缺少四维等级字段，请重试");
            }
            if (overall.isEmpty()) {
                overall = highest(vocab, syntax, discourse, schema);
            }
            return new JudgeResult(overall, vocab, syntax, discourse, schema, reason);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw BizException.badRequest("AI 返回解析失败：" + e.getMessage());
        }
    }

    private static String norm(String v) {
        v = v == null ? "" : v.trim().toUpperCase();
        return LEVEL_SET.contains(v) ? v : "";
    }

    private static String highest(String... levels) {
        String best = levels[0];
        for (String lv : levels) {
            if (indexOf(lv) > indexOf(best)) {
                best = lv;
            }
        }
        return best;
    }

    private static int indexOf(String level) {
        for (int i = 0; i < LevelService.LEVELS.length; i++) {
            if (LevelService.LEVELS[i].equals(level)) {
                return i;
            }
        }
        return -1;
    }

    private String artifactPath(long taskId, String type) {
        TaskArtifact a = artifactMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<TaskArtifact>()
                .eq(TaskArtifact::getTaskId, taskId)
                .eq(TaskArtifact::getType, type));
        return a == null ? null : a.getPath();
    }

    private String artifactText(long taskId, String type) {
        String path = artifactPath(taskId, type);
        if (path == null || !Files.exists(Path.of(path))) {
            return null;
        }
        try {
            return Files.readString(Path.of(path));
        } catch (Exception e) { log.debug("读取任务产物文本失败: {}", e.getClass().getSimpleName());
            return null;
        }
    }
}
