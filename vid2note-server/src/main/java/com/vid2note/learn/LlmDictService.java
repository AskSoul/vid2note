package com.vid2note.learn;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * LLM 英汉词典：用当前启用的大模型为内置词典缺音标的纯单词批量补齐英美音标，
 * 组装为独立词典库（释义/词形沿用 ECDICT），完成后回填主库缺失音标。
 * 库文件全局共享（dicts/LLM-EC.db），一次生成全体用户可用；断点续跑以库内音标覆盖度为进度，
 * 服务重启后由启动钩子按 llm-dict.gen 标记中登记的用户自动继续。
 */
@Service
public class LlmDictService {

    private static final Logger log = LoggerFactory.getLogger(LlmDictService.class);
    public static final String LLM_DICT_NAME = "LLM 英汉词典";
    /** 每次大模型调用携带的单词数（40 词 × 4 并发，与字幕翻译批处理同量级） */
    private static final int CALL_BATCH = 40;
    private static final int PARALLEL = 4;
    /** 每 N 批刷新一次词典行进度（约 20 秒） */
    private static final int PROGRESS_EVERY_BATCHES = 30;

    private static final String GEN_PROMPT = """
            你是 IPA 音标引擎。对用户给出的编号英文单词逐个给出英式与美式音标（IPA，均不含斜杠），\
            美式音标必须体现美式发音特点（如 r 化）。输出严格为每行一条：序号|英式音标|美式音标 \
            （个别无法给音标的行输出：序号||）。禁止输出编号行以外的任何文字。""";

    private final LearnDictMapper mapper;
    private final DictLibraryService lib;
    private final ProviderService providerService;
    private final LlmClient llmClient;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final java.util.concurrent.ExecutorService genPool =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "llm-dict-gen");
                t.setDaemon(true);
                return t;
            });

    public LlmDictService(LearnDictMapper mapper, DictLibraryService lib,
                          ProviderService providerService, LlmClient llmClient) {
        this.mapper = mapper;
        this.lib = lib;
        this.providerService = providerService;
        this.llmClient = llmClient;
    }

    // ================= 触发与登记 =================

    /** 触发生成（幂等）：已完成直接登记；进行中返回 building；空闲则提交后台任务 */
    public LearnDict start(long userId) {
        Path db = llmDbPath();
        LearnDict row = mapper.selectOne(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId)
                .eq(LearnDict::getName, LLM_DICT_NAME));
        if (row != null && LearnDict.STATUS_READY.equals(row.getStatus()) && Files.exists(db)) {
            return row;
        }
        if (!Files.exists(lib.builtinDbPath())) {
            throw new BizException("请先导入内置 ECDICT 词典，再生成 LLM 词典");
        }
        if (row == null) {
            row = new LearnDict();
            row.setUserId(userId);
            row.setName(LLM_DICT_NAME);
            row.setKind(LearnDict.KIND_LLM);
            row.setSortOrder(lib.nextSortOrder(userId));
            row.setEnabled(1);
        }
        row.setDbPath(db.toString());
        row.setCsvPath(null);
        // 统一走生成路径：doneFlag 已存在时 generate() 会先查缺口，无缺口秒级 markReady——
        // 旧实现直接 READY 短路，非连续失败批次漏补的词从此永远无法批量补齐
        row.setStatus(LearnDict.STATUS_BUILDING);
        row.setErrorMsg(running.get() ? "生成中…" : "排队中…");
        upsert(row);
        if (!running.compareAndSet(false, true)) {
            return row; // 已有生成在跑：结束时 finalizeWaiting 会统一刷新所有 BUILDING 行
        }
        final long rowId = row.getId();
        try {
            Files.writeString(genFlag(), String.valueOf(userId));
        } catch (Exception ignore) {
            // 标记写失败只影响重启续跑
        }
        genPool.submit(() -> {
            try {
                generate(userId, rowId);
            } catch (Exception e) {
                log.warn("LLM 词典生成失败: {}", e.getMessage(), e);
                LearnDict r = mapper.selectById(rowId);
                if (r != null) {
                    r.setStatus(LearnDict.STATUS_ERROR);
                    r.setErrorMsg(truncate(e.getMessage(), 200));
                    mapper.updateById(r);
                }
                finalizeWaiting(rowId, 0, e.getMessage());
                deleteGenFlag();
            } finally {
                running.set(false);
            }
        });
        return row;
    }

    /** 生成结束（成功/失败）时统一收尾其他用户并发登记的 BUILDING 行：
     *  旧实现只刷新发起者自己的行，后触发者的行永久卡「生成中…」 */
    private void finalizeWaiting(long excludeRowId, int wordCount, String errorMsg) {
        try {
            List<LearnDict> rows = mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                    .eq(LearnDict::getKind, LearnDict.KIND_LLM)
                    .eq(LearnDict::getStatus, LearnDict.STATUS_BUILDING));
            for (LearnDict r : rows) {
                if (r.getId() == null || r.getId() == excludeRowId) {
                    continue;
                }
                if (errorMsg == null) {
                    r.setStatus(LearnDict.STATUS_READY);
                    r.setErrorMsg(null);
                    r.setWordCount(wordCount);
                } else {
                    r.setStatus(LearnDict.STATUS_ERROR);
                    r.setErrorMsg(truncate(errorMsg, 200));
                }
                mapper.updateById(r);
            }
        } catch (Exception e) {
            log.warn("LLM 词典并发登记行收尾失败: {}", e.getMessage());
        }
    }

    /** 启动续跑：上次生成中断（服务重启）时按标记中登记的用户自动继续 */
    @jakarta.annotation.PostConstruct
    public void resumeIfNeeded() {
        Thread t = new Thread(() -> {
            try {
                Path gen = genFlag();
                if (!Files.exists(gen) || Files.exists(doneFlag())) {
                    return;
                }
                long uid = Long.parseLong(Files.readString(gen).trim());
                log.info("检测到未完成的 LLM 词典生成，自动续跑: userId={}", uid);
                start(uid);
            } catch (Exception e) {
                log.warn("LLM 词典续跑检查失败（忽略）: {}", e.getMessage());
            }
        }, "llm-dict-resume");
        t.setDaemon(true);
        t.start();
    }

    // ================= 生成主流程 =================

    private record Target(String word, boolean needUk, boolean needUs) {
    }

    private record Update(String word, boolean needUk, String uk, boolean needUs, String us) {
    }

    private void generate(long userId, long rowId) throws Exception {
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        if (p == null) {
            throw new BizException("未配置启用中的大模型供应商（设置 → 供应商），无法生成 LLM 词典");
        }
        String apiKey = providerService.decryptKey(p);

        // ① 目标词：主库中缺音标（英/美任缺其一）的纯单词
        List<Target> targets = collectTargets();
        if (targets.isEmpty()) {
            markReady(rowId, "没有需要补齐音标的单词");
            return;
        }

        // ② 组装库：从主库复制全部纯单词词条（INSERT OR IGNORE，断点续跑安全）
        buildBaseDb();

        // ③ 待补清单 = 目标词中库内仍缺对应音标的（重跑自动跳过已补齐的）
        List<Target> pending = collectPending(targets);
        long done = targets.size() - pending.size();
        progress(rowId, done, targets.size());
        if (!pending.isEmpty()) {
            long generated = generatePhonetics(p, apiKey, rowId, pending, done, targets.size());
            log.info("LLM 音标生成完成: 补齐 {}/{} 词", generated, pending.size());
        }

        // ④ 完成：回填主库缺失音标 → 标记完成 → 登记词条数
        backfillMainDb();
        int count = (int) lib.countEntries(llmDbPath());
        Files.writeString(doneFlag(), String.valueOf(count));
        deleteGenFlag();
        markReady(rowId, null);
        finalizeWaiting(rowId, count, null);
    }

    /** 主库缺音标的纯单词（短语/数字杂项由查词自愈兜底，不进批量生成） */
    private List<Target> collectTargets() throws Exception {
        List<Target> targets = new ArrayList<>();
        try (Connection conn = DictSqliteSupport.openReadOnly(lib.builtinDbPath().toString())) {
            if (conn == null) {
                return targets;
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT word, phonetic, us_phonetic FROM entries "
                            + "WHERE word NOT LIKE '% %' AND length(word) <= 24 "
                            + "AND translation IS NOT NULL AND translation != ''");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String w = rs.getString(1);
                    if (!w.matches("[A-Za-z][A-Za-z'-]*")) {
                        continue;
                    }
                    boolean needUk = blank(rs.getString(2));
                    boolean needUs = blank(rs.getString(3));
                    if (needUk || needUs) {
                        targets.add(new Target(w, needUk, needUs));
                    }
                }
            }
        }
        return targets;
    }

    /** 从主库复制全部纯单词词条到生成库（含已有音标/释义/词形） */
    private void buildBaseDb() throws Exception {
        Files.createDirectories(llmDbPath().getParent());
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(llmDbPath()))) {
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("CREATE TABLE IF NOT EXISTS entries(word TEXT PRIMARY KEY COLLATE NOCASE, "
                        + "phonetic TEXT, us_phonetic TEXT, translation TEXT, exchange TEXT)");
                String ecPath = lib.builtinDbPath().toString().replace('\\', '/');
                st.execute("ATTACH DATABASE '" + ecPath + "' AS ec");
                st.executeUpdate("INSERT OR IGNORE INTO entries(word, phonetic, us_phonetic, translation, exchange) "
                        + "SELECT word, phonetic, us_phonetic, translation, exchange FROM ec.entries "
                        + "WHERE translation != '' AND word NOT LIKE '% %' AND length(word) <= 24");
            }
        }
        log.info("LLM 词典基础词条复制完成: {} 词", lib.countEntries(llmDbPath()));
    }

    /** 目标词中生成库仍缺对应音标的（断点续跑：已补齐的自动跳过） */
    private List<Target> collectPending(List<Target> targets) throws Exception {
        List<Target> pending = new ArrayList<>();
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(llmDbPath()));
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT phonetic, us_phonetic FROM entries WHERE word = ? COLLATE NOCASE")) {
            for (Target t : targets) {
                ps.setString(1, t.word());
                try (ResultSet rs = ps.executeQuery()) {
                    boolean needUk = t.needUk();
                    boolean needUs = t.needUs();
                    if (rs.next()) {
                        needUk = needUk && blank(rs.getString(1));
                        needUs = needUs && blank(rs.getString(2));
                    }
                    if (needUk || needUs) {
                        pending.add(new Target(t.word(), needUk, needUs));
                    }
                }
            }
        }
        return pending;
    }

    /** 分批并发调用大模型补音标，返回成功写入的词数 */
    private long generatePhonetics(UserProvider p, String apiKey, long rowId, List<Target> pending,
                                   long doneStart, long total) throws Exception {
        java.util.concurrent.ExecutorService calls =
                java.util.concurrent.Executors.newFixedThreadPool(PARALLEL);
        long done = doneStart;
        int batchNo = 0;
        int failedBatches = 0;
        int consecutiveFailures = 0;
        try {
            for (int from = 0; from < pending.size(); from += CALL_BATCH * PARALLEL) {
                List<List<Target>> chunk = new ArrayList<>();
                for (int i = from; i < Math.min(from + CALL_BATCH * PARALLEL, pending.size()); i += CALL_BATCH) {
                    chunk.add(pending.subList(i, Math.min(i + CALL_BATCH, pending.size())));
                }
                List<java.util.concurrent.Future<List<Update>>> futures = new ArrayList<>();
                for (List<Target> batch : chunk) {
                    futures.add(calls.submit(() -> callLlm(p, apiKey, batch)));
                }
                List<Update> ups = new ArrayList<>();
                for (java.util.concurrent.Future<List<Update>> f : futures) {
                    try {
                        ups.addAll(f.get());
                        consecutiveFailures = 0;
                    } catch (Exception e) {
                        failedBatches++;
                        consecutiveFailures++;
                        log.warn("LLM 音标批次失败（该批跳过，续跑重试）: {}", e.getMessage());
                    }
                }
                // 熔断：连续多批失败说明供应商不可用（余额不足/网络/风控），整体中止而非空转数小时
                if (consecutiveFailures >= 8) {
                    throw new BizException("大模型连续调用失败（余额不足或服务异常），生成已中止；"
                            + "解决后点词典行的「重新生成」自动续跑");
                }
                applyUpdates(ups);
                done += ups.size();
                if (++batchNo % PROGRESS_EVERY_BATCHES == 0) {
                    progress(rowId, done, total);
                }
            }
        } finally {
            calls.shutdownNow();
        }
        if (failedBatches > 0) {
            log.warn("LLM 音标生成有 {} 批失败，对应词保持缺失（下次触发生成自动续补）", failedBatches);
        }
        return done - doneStart;
    }

    /** 单批调用：网络/格式失败整体重试一次，仍失败抛异常（该批词保持缺失） */
    private List<Update> callLlm(UserProvider p, String apiKey, List<Target> batch) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < batch.size(); i++) {
            sb.append(i + 1).append(". ").append(batch.get(i).word()).append('\n');
        }
        List<LlmClient.ChatMessage> msgs = List.of(
                LlmClient.ChatMessage.system(GEN_PROMPT), LlmClient.ChatMessage.user(sb.toString()));
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String content;
            try {
                try {
                    content = llmClient.chatDirect(p.getBaseUrl(), apiKey, p.getModel(), msgs, 2000, true);
                } catch (Exception e) {
                    // 不支持 thinking 参数的模型降级普通调用
                    content = llmClient.chatDirect(p.getBaseUrl(), apiKey, p.getModel(), msgs, 2000, false);
                }
            } catch (Exception e) {
                last = e;
                continue;
            }
            List<Update> ups = parseReply(batch, content);
            if (ups != null) {
                return ups;
            }
            last = new IllegalStateException("输出格式不符");
        }
        throw last == null ? new IllegalStateException("生成失败") : last;
    }

    /** 解析 "序号|英|美" 行；序号覆盖率不足 60% 视为整体格式失败触发重试 */
    private List<Update> parseReply(List<Target> batch, String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        Map<Integer, String[]> byIdx = new java.util.HashMap<>();
        java.util.regex.Pattern line = java.util.regex.Pattern.compile("^(\\d+)\\s*\\|\\s*([^|]*)\\|\\s*([^|]*)$");
        for (String raw : content.trim().split("\\R")) {
            var m = line.matcher(raw.trim());
            if (m.matches()) {
                byIdx.put(Integer.parseInt(m.group(1)), new String[]{m.group(2).trim(), m.group(3).trim()});
            }
        }
        if (byIdx.size() < batch.size() * 6 / 10) {
            return null;
        }
        List<Update> ups = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            Target t = batch.get(i);
            String[] v = byIdx.get(i + 1);
            if (v == null) {
                continue;
            }
            String uk = t.needUk() ? sanitize(v[0], true) : "";
            String us = t.needUs() ? sanitize(v[1], false) : "";
            if ((t.needUk() && uk.isEmpty()) && (t.needUs() && us.isEmpty())) {
                continue; // 两侧都无效：保持缺失，下次查词自愈兜底
            }
            ups.add(new Update(t.word(), t.needUk(), uk, t.needUs(), us));
        }
        return ups;
    }

    /** 音标输出归一化 + 白名单校验，不合法返回空串 */
    private String sanitize(String raw, boolean british) {
        String s = DictPhonetics.normalizePhonetic(raw, british);
        return DictPhonetics.isValidIpa(s) ? s : "";
    }

    /** 只写缺失侧（CASE 按需覆盖），已有音标不覆盖 */
    private void applyUpdates(List<Update> ups) throws Exception {
        if (ups.isEmpty()) {
            return;
        }
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(llmDbPath()));
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE entries SET phonetic = CASE WHEN ? THEN ? ELSE phonetic END, "
                             + "us_phonetic = CASE WHEN ? THEN ? ELSE us_phonetic END WHERE word = ? COLLATE NOCASE")) {
            for (Update u : ups) {
                ps.setInt(1, u.needUk() ? 1 : 0);
                ps.setString(2, u.uk());
                ps.setInt(3, u.needUs() ? 1 : 0);
                ps.setString(4, u.us());
                ps.setString(5, u.word());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** 生成音标回填主库（只填缺失位，不覆盖 ECDICT/CMU 已有值；幂等） */
    private void backfillMainDb() throws Exception {
        long n = 0;
        try (Connection mc = DriverManager.getConnection("jdbc:sqlite:" + lib.builtinDbPath());
             Connection gc = DictSqliteSupport.openReadOnly(llmDbPath().toString())) {
            if (gc == null) {
                return;
            }
            try (Statement st = mc.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
            }
            try (PreparedStatement sel = gc.prepareStatement(
                    "SELECT word, phonetic, us_phonetic FROM entries "
                            + "WHERE (phonetic IS NOT NULL AND phonetic != '') OR (us_phonetic IS NOT NULL AND us_phonetic != '')");
                 PreparedStatement upd = mc.prepareStatement(
                         "UPDATE entries SET phonetic = CASE WHEN phonetic IS NULL OR phonetic = '' THEN ? ELSE phonetic END, "
                                 + "us_phonetic = CASE WHEN us_phonetic IS NULL OR us_phonetic = '' THEN ? ELSE us_phonetic END "
                                 + "WHERE word = ? COLLATE NOCASE")) {
                int inBatch = 0;
                try (ResultSet rs = sel.executeQuery()) {
                    while (rs.next()) {
                        String uk = rs.getString(2);
                        String us = rs.getString(3);
                        if (blank(uk) && blank(us)) {
                            continue;
                        }
                        upd.setString(1, uk);
                        upd.setString(2, us);
                        upd.setString(3, rs.getString(1));
                        upd.addBatch();
                        if (++inBatch >= 4000) {
                            n += java.util.Arrays.stream(upd.executeBatch()).sum();
                            inBatch = 0;
                        }
                    }
                }
                if (inBatch > 0) {
                    n += java.util.Arrays.stream(upd.executeBatch()).sum();
                }
            }
        }
        log.info("LLM 词典音标回填主库: {} 条", n);
    }

    // ================= 进度与登记 =================

    private void progress(long rowId, long done, long total) {
        try {
            LearnDict r = mapper.selectById(rowId);
            if (r != null) {
                r.setErrorMsg("生成中 " + done + "/" + total);
                mapper.updateById(r);
            }
        } catch (Exception ignore) {
            // 进度刷新失败不影响生成
        }
    }

    private void markReady(long rowId, String ignored) {
        LearnDict r = mapper.selectById(rowId);
        if (r != null) {
            r.setStatus(LearnDict.STATUS_READY);
            r.setErrorMsg(null);
            r.setWordCount((int) lib.countEntries(llmDbPath()));
            mapper.updateById(r);
        }
    }

    private void upsert(LearnDict row) {
        if (row.getId() == null) {
            row.setCreatedAt(LocalDateTime.now());
            mapper.insert(row);
        } else {
            mapper.updateById(row);
        }
    }

    // ================= 路径与小工具 =================

    private Path llmDbPath() {
        return lib.dictsRoot().resolve("LLM-EC.db");
    }

    private Path doneFlag() {
        return lib.dictsRoot().resolve("llm-dict.done");
    }

    private Path genFlag() {
        return lib.dictsRoot().resolve("llm-dict.gen");
    }

    private void deleteGenFlag() {
        try {
            Files.deleteIfExists(genFlag());
        } catch (Exception ignore) {
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String truncate(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
