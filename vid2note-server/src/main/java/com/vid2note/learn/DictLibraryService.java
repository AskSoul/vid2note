package com.vid2note.learn;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import com.vid2note.learn.dto.DictVO;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.ProviderService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserProvider;
import com.vid2note.user.UserSetting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 词典库：内置 ECDICT 英汉词典（MIT，可商用，约 77 万词）+ 用户上传的自定义词典（CSV）。
 * 导入为 SQLite 索引文件（本地查询毫秒级），查词顺序 = 默认词典 → 启用的备用词典 → 预生成词汇 → 查词接口。
 * 内置词典文件全局共享（下载一次），每用户在 learn_dict 表登记启用状态与顺序。
 */
@Service
public class DictLibraryService {

    private static final Logger log = LoggerFactory.getLogger(DictLibraryService.class);
    public static final String BUILTIN_NAME = "ECDICT 英汉词典";
    private static final int BATCH = 4000;

    private final LearnDictMapper mapper;
    private final AppProperties props;
    private final LlmClient llmClient;
    private final ProviderService providerService;
    private final SettingsService settingsService;
    /** 内置词典全局下载锁（文件共享，只需下载一次） */
    private final AtomicBoolean builtinDownloading = new AtomicBoolean(false);
    /** 导入专用单线程池（下载+导入耗时长，不占用业务线程） */
    private final java.util.concurrent.ExecutorService importPool =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "dict-import");
                t.setDaemon(true);
                return t;
            });
    /** 音标补齐队列去重（word 小写 → 处理中/已入队） */
    private final java.util.Set<String> phonicPending =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    public DictLibraryService(LearnDictMapper mapper, AppProperties props, LlmClient llmClient,
                              ProviderService providerService, SettingsService settingsService) {
        this.mapper = mapper;
        this.props = props;
        this.llmClient = llmClient;
        this.providerService = providerService;
        this.settingsService = settingsService;
    }

    // ================= 管理 =================

    public List<LearnDict> list(long userId) {
        return mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId)
                .orderByAsc(LearnDict::getSortOrder)
                .orderByAsc(LearnDict::getId));
    }

    private LearnDict mustOwned(long userId, long id) {
        LearnDict d = mapper.selectById(id);
        if (d == null || !d.getUserId().equals(userId)) {
            throw new BizException("词典不存在");
        }
        return d;
    }

    /** 触发内置词典下载+导入（全局文件共享；已有可用全局文件时直接登记启用） */
    public LearnDict startBuiltinDownload(long userId) {
        LearnDict existing = mapper.selectOne(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId)
                .eq(LearnDict::getName, BUILTIN_NAME));
        if (existing != null && LearnDict.STATUS_READY.equals(existing.getStatus())) {
            return existing;
        }
        Path db = builtinDbPath();
        LearnDict row = existing == null ? new LearnDict() : existing;
        row.setUserId(userId);
        row.setName(BUILTIN_NAME);
        row.setKind(LearnDict.KIND_BUILTIN);
        row.setDbPath(db.toString());
        row.setCsvPath(null);
        row.setEnabled(1);
        row.setSortOrder(nextSortOrder(userId));
        if (Files.exists(db)) {
            // 全局文件已在（其他用户下载过）：直接建索引统计后标记可用
            row.setStatus(LearnDict.STATUS_BUILDING);
            row.setErrorMsg(null);
            upsert(row);
            long count = countEntries(db);
            row.setWordCount((int) count);
            row.setStatus(LearnDict.STATUS_READY);
            upsert(row);
            return row;
        }
        if (!builtinDownloading.compareAndSet(false, true)) {
            row.setStatus(LearnDict.STATUS_BUILDING);
            row.setErrorMsg(null);
            upsert(row);
            return row;
        }
        row.setStatus(LearnDict.STATUS_BUILDING);
        row.setErrorMsg(null);
        upsert(row);
        final long rowId = row.getId();
        importPool.submit(() -> {
            try {
                downloadAndImportBuiltin(db);
                long count = countEntries(db);
                LearnDict r = mapper.selectById(rowId);
                if (r != null) {
                    r.setWordCount((int) count);
                    r.setStatus(LearnDict.STATUS_READY);
                    r.setErrorMsg(null);
                    mapper.updateById(r);
                }
                log.info("内置词典导入完成: words={}", count);
                finalizeBuiltinWaiting(rowId, (int) count, null);
            } catch (Exception e) {
                log.warn("内置词典下载/导入失败: {}", e.getMessage());
                LearnDict r = mapper.selectById(rowId);
                if (r != null) {
                    r.setStatus(LearnDict.STATUS_ERROR);
                    r.setErrorMsg(truncate(e.getMessage(), 240));
                    mapper.updateById(r);
                }
                finalizeBuiltinWaiting(rowId, 0, e.getMessage());
            } finally {
                builtinDownloading.set(false);
            }
        });
        return row;
    }

    /** 下载结束（成功/失败）时统一收尾其他用户并发登记的 BUILDING 行（旧实现永久卡「导入中」） */
    private void finalizeBuiltinWaiting(long excludeRowId, int wordCount, String errorMsg) {
        try {
            List<LearnDict> rows = mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                    .eq(LearnDict::getKind, LearnDict.KIND_BUILTIN)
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
                    r.setErrorMsg(truncate(errorMsg, 240));
                }
                mapper.updateById(r);
            }
        } catch (Exception e) {
            log.warn("内置词典并发登记行收尾失败: {}", e.getMessage());
        }
    }

    /** 上传自定义词典 CSV（ECDICT 兼容表头或 word,phonetic,translation 最简三列） */
    public LearnDict importCustom(long userId, String name, InputStream csvStream) {
        String safeName = truncate(name == null || name.isBlank() ? "自定义词典" : name.trim(), 64);
        List<LearnDict> same = mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId).eq(LearnDict::getName, safeName));
        if (!same.isEmpty()) {
            throw new BizException("已存在同名词典「" + safeName + "」，请先删除或改名");
        }
        Path dir = userDictDir(userId);
        try {
            Files.createDirectories(dir);
            Path csv = dir.resolve("dict-" + System.currentTimeMillis() + ".csv");
            try (InputStream in = csvStream) {
                Files.copy(in, csv, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                Files.deleteIfExists(csv); // 上传流中断不留半截 CSV
                throw e;
            }
            Path db = csv.resolveSibling(csv.getFileName().toString().replace(".csv", ".db"));
            long count = importCsvToSqlite(csv, db, null);
            if (count <= 0) {
                Files.deleteIfExists(csv);
                throw new BizException("词典文件没有可用的词条（需含 word 与 translation/释义 列）");
            }
            LearnDict row = new LearnDict();
            row.setUserId(userId);
            row.setName(safeName);
            row.setKind(LearnDict.KIND_CUSTOM);
            row.setDbPath(db.toString());
            row.setCsvPath(csv.toString());
            row.setWordCount((int) count);
            row.setEnabled(1);
            row.setSortOrder(nextSortOrder(userId));
            row.setStatus(LearnDict.STATUS_READY);
            mapper.insert(row);
            log.info("自定义词典导入完成: user={}, name={}, words={}", userId, safeName, count);
            return row;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("自定义词典导入失败: {}", e.getMessage());
            throw new BizException("词典导入失败：" + e.getClass().getSimpleName());
        }
    }

    public void setEnabled(long userId, long id, boolean enabled) {
        LearnDict d = mustOwned(userId, id);
        d.setEnabled(enabled ? 1 : 0);
        mapper.updateById(d);
    }

    /** 设为默认词典：sort_order 提到当前最小之前 */
    public void setDefault(long userId, long id) {
        LearnDict d = mustOwned(userId, id);
        Integer min = mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId)
                .orderByAsc(LearnDict::getSortOrder)
                .last("LIMIT 1"))
                .stream().findFirst().map(LearnDict::getSortOrder).orElse(0);
        d.setSortOrder((min == null ? 0 : min) - 1);
        d.setEnabled(1);
        mapper.updateById(d);
    }

    public void delete(long userId, long id) {
        LearnDict d = mustOwned(userId, id);
        mapper.deleteById(id);
        if (LearnDict.KIND_CUSTOM.equals(d.getKind())) {
            try {
                if (d.getDbPath() != null) Files.deleteIfExists(Path.of(d.getDbPath()));
                if (d.getCsvPath() != null) Files.deleteIfExists(Path.of(d.getCsvPath()));
            } catch (Exception e) {
                log.warn("自定义词典文件清理失败（忽略）: {}", e.getMessage());
            }
        }
    }

    // ================= 查询 =================

    /** 命中元数据：词条 + 提供命中的词典索引文件（音标补齐写回用） */
    public record LookupHit(DictVO vo, String dbPath, String servedWord) {
    }

    /** 依次查启用的词典（默认词典在最前），未命中返回 null */
    public DictVO lookup(long userId, String word) {
        LookupHit hit = lookupWithMeta(userId, word);
        return hit == null ? null : hit.vo();
    }

    /** 同 lookup，额外带回命中的词典 db 路径与实际命中的词头（屈折还原后） */
    public LookupHit lookupWithMeta(long userId, String word) {
        List<LearnDict> dicts = mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId)
                .eq(LearnDict::getEnabled, 1)
                .eq(LearnDict::getStatus, LearnDict.STATUS_READY)
                .orderByAsc(LearnDict::getSortOrder)
                .orderByAsc(LearnDict::getId));
        for (LearnDict d : dicts) {
            String[] served = new String[1];
            DictVO vo = queryDict(d.getDbPath(), d.getName(), word, served);
            if (vo != null) {
                return new LookupHit(vo, d.getDbPath(), served[0]);
            }
        }
        // 买家无自配词典：回退全局内置 ECDICT（全局共享文件，管理员预下载一次即可；查词主路径零成本）
        java.nio.file.Path db = builtinDbPath();
        if (Files.exists(db)) {
            String[] served = new String[1];
            DictVO vo = queryDict(db.toString(), BUILTIN_NAME, word, served);
            if (vo != null) {
                return new LookupHit(vo, db.toString(), served[0]);
            }
        }
        return null;
    }

    /**
     * 内置 ECDICT 全局库批量查词（整句 IPA 拼装/买家无词典回退用）：
     * 单连接复用语句 + 屈折还原候选，秒级；key=词头小写。
     */
    public Map<String, DictVO> lookupBuiltinBatch(List<String> words) {
        Map<String, DictVO> out = new java.util.LinkedHashMap<>();
        if (words == null || words.isEmpty()) {
            return out;
        }
        java.nio.file.Path db = builtinDbPath();
        if (!java.nio.file.Files.exists(db)) {
            return out;
        }
        ensureUsColumn(db.toString());
        try (Connection conn = DictSqliteSupport.openReadOnly(db.toString())) {
            if (conn == null) {
                return out;
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT word, phonetic, us_phonetic, translation, exchange FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
                for (String w : words) {
                    if (out.containsKey(w.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    DictVO vo = queryCandidates(ps, BUILTIN_NAME, w);
                    if (vo != null) {
                        out.put(w.toLowerCase(Locale.ROOT), vo);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("内置词典批量查询失败: {}", e.getMessage());
        }
        return out;
    }

    /**
     * 批量查词（词汇生成用）：每本词典只开一次连接、只准备一次语句，800 词从 ~70s 降到秒级。
     * key=词头小写；查到的词不再进入后续词典。
     */
    public Map<String, DictVO> lookupBatch(long userId, List<String> words) {
        Map<String, DictVO> out = new java.util.LinkedHashMap<>();
        if (words == null || words.isEmpty()) {
            return out;
        }
        List<LearnDict> dicts = mapper.selectList(new LambdaQueryWrapper<LearnDict>()
                .eq(LearnDict::getUserId, userId)
                .eq(LearnDict::getEnabled, 1)
                .eq(LearnDict::getStatus, LearnDict.STATUS_READY)
                .orderByAsc(LearnDict::getSortOrder)
                .orderByAsc(LearnDict::getId));
        for (LearnDict d : dicts) {
            if (out.size() >= words.size()) {
                break;
            }
            ensureUsColumn(d.getDbPath());
            try (Connection conn = DictSqliteSupport.openReadOnly(d.getDbPath())) {
                if (conn == null) {
                    continue;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT word, phonetic, us_phonetic, translation, exchange FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
                    for (String w : words) {
                        if (out.containsKey(w.toLowerCase(Locale.ROOT))) {
                            continue;
                        }
                        DictVO vo = queryCandidates(ps, d.getName(), w);
                        if (vo != null) {
                            out.put(w.toLowerCase(Locale.ROOT), vo);
                        }
                    }
                }
            } catch (Exception e) {
                // 单个词典文件异常不影响其他词典
            }
        }
        return out;
    }

    /** 已确认存在 us_phonetic 列的词典文件（存量库首次访问时 ALTER 补齐） */
    private final java.util.Set<String> usColumnEnsured =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** 确保 entries 表有 us_phonetic 列（美式音标，音标自愈补齐写入目标）；每路径每进程只查一次 */
    private void ensureUsColumn(String dbPath) {
        if (dbPath == null || !Files.exists(Path.of(dbPath)) || usColumnEnsured.contains(dbPath)) {
            return;
        }
        synchronized (usColumnEnsured) {
            if (usColumnEnsured.contains(dbPath)) {
                return;
            }
            try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(dbPath));
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA table_info(entries)")) {
                boolean has = false;
                while (rs.next()) {
                    if ("us_phonetic".equalsIgnoreCase(rs.getString("name"))) {
                        has = true;
                        break;
                    }
                }
                if (!has) {
                    try (Statement alt = conn.createStatement()) {
                        alt.execute("ALTER TABLE entries ADD COLUMN us_phonetic TEXT");
                    }
                    log.info("词典索引已补齐 us_phonetic 列: {}", dbPath);
                }
                usColumnEnsured.add(dbPath);
            } catch (Exception e) {
                log.warn("us_phonetic 列检查失败（下次重试）: {} -> {}", dbPath, e.getMessage());
            }
        }
    }

    // ================= 词频数据（难度定级 LevelService 数据源，2026-11-15） =================

    /** 已确认存在词频列的词典文件（存量库首次访问时 ALTER 补齐） */
    private final java.util.Set<String> freqColumnsEnsured =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** 确保 entries 表有词频三列（bnc/frq/tags）；每路径每进程只查一次。列已在新建导入时带上，存量库按需补 */
    private void ensureFreqColumns(String dbPath) {
        if (dbPath == null || !Files.exists(Path.of(dbPath)) || freqColumnsEnsured.contains(dbPath)) {
            return;
        }
        synchronized (freqColumnsEnsured) {
            if (freqColumnsEnsured.contains(dbPath)) {
                return;
            }
            try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(dbPath))) {
                DictSqliteSupport.ensureFreqColumns(conn);
                freqColumnsEnsured.add(dbPath);
            } catch (Exception e) {
                log.warn("词频列检查失败（下次重试）: {} -> {}", dbPath, e.getMessage());
            }
        }
    }

    /** 频率回填完成标记（回填分钟级，中断自愈：标记缺失时下次重跑，UPDATE 幂等无害） */
    private Path freqBackfillFlag() {
        return builtinDbPath().resolveSibling("freq-backfill.flag");
    }

    /** 词频数据是否就绪（列存在且已回填）。ready=false 时 waitFor=true 阻塞执行回填（一次性分钟级），
     *  false 只检查不触发下载（note 懒算路径用，避免用户请求里挂分钟级下载） */
    public boolean ensureFreqData(boolean waitFor) {
        Path db = builtinDbPath();
        if (!Files.exists(db)) {
            return false; // 内置词典未下载：定级无数据源，调用方按未就绪跳过
        }
        ensureFreqColumns(db.toString());
        if (Files.exists(freqBackfillFlag())) {
            return true;
        }
        if (!waitFor) {
            return false;
        }
        synchronized (this) {
            if (Files.exists(freqBackfillFlag())) {
                return true;
            }
            try {
                long n;
                try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db.toString()))) {
                    n = DictSqliteSupport.backfillFreqFromCsv(conn, resolveFreqCsv());
                }
                Files.writeString(freqBackfillFlag(), String.valueOf(n));
                log.info("内置词典词频回填完成: {} 条", n);
                return true;
            } catch (Exception e) {
                log.warn("词频回填失败（不影响任务主流程，定级暂不可用）: {}", e.getMessage());
                return false;
            }
        }
    }

    /** 回填源 CSV：本地 dicts 目录已有则直接用，缺了走内置镜像下载（与词典导入同源） */
    private Path resolveFreqCsv() throws Exception {
        Path local = builtinDbPath().resolveSibling("ecdict.csv");
        if (Files.exists(local)) {
            return local;
        }
        Path tmp = builtinDbPath().resolveSibling("ECDICT.freq.csv");
        Exception last = null;
        for (String url : builtinUrls()) {
            try {
                log.info("下载词频源 CSV: {}", url);
                HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", "vid2note")
                        .timeout(java.time.Duration.ofMinutes(10))
                        .GET().build();
                HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (resp.statusCode() != 200) {
                    throw new IllegalStateException("HTTP " + resp.statusCode());
                }
                // ZIP 源时取包内第一个 CSV（与导入同兼容路径）
                if (url.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    try (ZipInputStream zis = new ZipInputStream(resp.body(), StandardCharsets.UTF_8)) {
                        ZipEntry entry;
                        boolean found = false;
                        while ((entry = zis.getNextEntry()) != null) {
                            if (entry.isDirectory() || !entry.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) continue;
                            Files.copy(zis, tmp, StandardCopyOption.REPLACE_EXISTING);
                            found = true;
                            break;
                        }
                        if (!found) throw new IllegalStateException("压缩包中没有 CSV");
                    }
                } else {
                    Files.copy(resp.body(), tmp, StandardCopyOption.REPLACE_EXISTING);
                }
                return tmp;
            } catch (Exception e) {
                last = e;
                log.warn("词频源下载失败（尝试下一个）: {} -> {}", url, e.getMessage());
            }
        }
        throw new IllegalStateException("词频源 CSV 全部下载失败：" + (last == null ? "未知" : last.getMessage()));
    }

    /** 内置库批量查词频（LevelService 定级数据源）：单连接逐词 + 屈折还原候选，
     *  key=查询词小写，值=首个命中候选行的频率信息（可能来自原形行——ECDICT 变形词行 exchange 0: 指回原形） */
    public Map<String, DictSqliteSupport.RankRow> rankTagsBatch(List<String> words) {
        Map<String, DictSqliteSupport.RankRow> out = new java.util.LinkedHashMap<>();
        if (words == null || words.isEmpty()) {
            return out;
        }
        Path db = builtinDbPath();
        if (!Files.exists(db)) {
            return out;
        }
        ensureFreqColumns(db.toString());
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db.toString()))) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT word, exchange, bnc, frq, tags FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
                for (String w : words) {
                    String key = w.toLowerCase(Locale.ROOT);
                    if (out.containsKey(key)) {
                        continue;
                    }
                    DictSqliteSupport.RankRow row = DictSqliteSupport.rankQuery(ps, w);
                    if (row != null) {
                        out.put(key, row);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("内置词典词频批量查询失败: {}", e.getMessage());
        }
        return out;
    }

    // ================= CEFR-J 词表（#25 2026-11-19，难度定级第一优先词带数据源） =================

    /** classpath 内置 TSV（8,845 词 → CEFR 六档，UTF-8 BOM + CRLF） */
    private static final String CEFR_J_RESOURCE = "/dict/CEFR-J_wordlist.tsv";
    private static final java.util.Set<String> CEFR_LEVELS =
            java.util.Set.of("A1", "A2", "B1", "B2", "C1", "C2");

    /**
     * CEFR-J Wordlist Ver 1.6（CC BY-SA 4.0，https://cefr-j.org/，商用需署名——docs/04 台账已记）：
     * A1:1084/A2:1272/B1:2174/B2:2490/C1:929/C2:896，含 155 条多词表达。比 rank 分档严格
     * （energy→B2 vs ECDICT rank≈900=A1/A2——语料频率≠习得顺序，正是「词简单听感难」口语素材
     * 系统性偏低的词汇侧根源）。首次使用导入内置库 cefr 表（标记文件防重跑）。
     */
    private Path cefrFlag() {
        return builtinDbPath().resolveSibling("cefr-j.flag");
    }

    /**
     * 确保内置库有 cefr 表（classpath TSV 一次性导入，秒级）。文件缺失/解析失败返回 false——
     * 定级退化为纯 ECDICT 链（LevelService 对空 cefr map 自然兜底），下次调用重试。
     */
    public boolean ensureCefrTable() {
        Path db = builtinDbPath();
        if (!Files.exists(db)) {
            return false;
        }
        if (Files.exists(cefrFlag())) {
            return true;
        }
        synchronized (this) {
            if (Files.exists(cefrFlag())) {
                return true;
            }
            try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db))) {
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE TABLE IF NOT EXISTS cefr(word TEXT PRIMARY KEY COLLATE NOCASE, level TEXT)");
                }
                int n;
                try (java.io.InputStreamReader in = new java.io.InputStreamReader(
                        getClass().getResourceAsStream(CEFR_J_RESOURCE), StandardCharsets.UTF_8);
                     BufferedReader reader = new BufferedReader(in);
                     PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO cefr(word, level) VALUES(?,?)")) {
                    // TSV 两列：词头→等级。BOM 在首行行首（\uFEFF 不是 Java isWhitespace，strip 剥不掉，须显式去掉）
                    n = 0;
                    int inBatch = 0;
                    String line;
                    while ((line = reader.readLine()) != null) {
                        line = line.replace("\uFEFF", "").trim();
                        int tab = line.indexOf('\t');
                        if (tab <= 0) {
                            continue;
                        }
                        String word = line.substring(0, tab).trim().toLowerCase(Locale.ROOT);
                        String level = line.substring(tab + 1).trim().toUpperCase(Locale.ROOT);
                        if (word.isEmpty() || !CEFR_LEVELS.contains(level)) {
                            continue;
                        }
                        ps.setString(1, word);
                        ps.setString(2, level);
                        ps.addBatch();
                        if (++inBatch >= BATCH) {
                            n += java.util.Arrays.stream(ps.executeBatch()).sum();
                            inBatch = 0;
                        }
                    }
                    if (inBatch > 0) {
                        n += java.util.Arrays.stream(ps.executeBatch()).sum();
                    }
                }
                Files.writeString(cefrFlag(), String.valueOf(n));
                log.info("CEFR-J 词表导入完成: {} 词", n);
                return true;
            } catch (Exception e) {
                log.warn("CEFR-J 词表导入失败（定级退化为 ECDICT 链，下次重试）: {}", e.getMessage());
                return false;
            }
        }
    }

    /**
     * 批量查 CEFR-J 等级（LevelService 定级第一优先带源）：key=查询词小写，值=CEFR 等级串（A1..C2）。
     * 词形还原候选与缩写展开复用 ECDICT 同款（wordCandidates/contractionCandidates）；表未就绪返回空 map。
     */
    public Map<String, String> cefrBatch(List<String> words) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        if (words == null || words.isEmpty() || !ensureCefrTable()) {
            return out;
        }
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(builtinDbPath().toString()))) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT level FROM cefr WHERE word = ? COLLATE NOCASE LIMIT 1")) {
                for (String w : words) {
                    String key = w == null ? "" : w.trim().toLowerCase(Locale.ROOT);
                    if (key.isEmpty() || out.containsKey(key)) {
                        continue;
                    }
                    // 查询顺序：原词 → 屈折还原 → 缩写展开（CEFR-J 词头以原形/词条形态收录）
                    List<String> candidates = new ArrayList<>();
                    candidates.add(key);
                    candidates.addAll(DictSqliteSupport.wordCandidates(key));
                    candidates.addAll(DictSqliteSupport.contractionCandidates(key));
                    for (String cand : candidates) {
                        ps.setString(1, cand);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                out.put(key, rs.getString(1));
                                break;
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("CEFR-J 批量查询失败: {}", e.getMessage());
        }
        return out;
    }

    /** 单词查询入口：精确 → 常见屈折还原；servedWord 回传实际命中的词头 */
    private DictVO queryDict(String dbPath, String dictName, String word, String[] servedWord) {
        if (word == null || word.isBlank() || !Files.exists(Path.of(dbPath))) {
            return null;
        }
        ensureUsColumn(dbPath);
        try (Connection conn = DictSqliteSupport.openReadOnly(dbPath)) {
            if (conn == null) {
                return null;
            }
            DictVO vo;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT word, phonetic, us_phonetic, translation, exchange FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
                vo = queryCandidates(ps, dictName, word, servedWord);
            } catch (Exception e) {
                return null;
            }
            if (vo != null) {
                vo = enrichForms(conn, vo, word, servedWord == null ? null : servedWord[0]);
            }
            return vo;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 词形变化补全：屈折词条（如 scrolling）自带条目的 exchange 常缺词形或原形代号是脏数据，
     * 合并原形词条的词形（原形缺失/查不到时用屈折还原候选兜底），让「更多释义」有实际内容。
     */
    private DictVO enrichForms(Connection conn, DictVO vo, String word, String served) {
        List<DictVO.WordForm> extra = new ArrayList<>();
        String lemma = vo.lemma();
        if (lemma != null && !lemma.isEmpty() && (served == null || !lemma.equalsIgnoreCase(served))) {
            extra = formsOfLemma(conn, lemma);
        }
        if (extra.isEmpty()) {
            extra = formsFromInflections(conn, word, served);
        }
        if (extra.isEmpty()) {
            return vo;
        }
        List<DictVO.WordForm> merged = new ArrayList<>(vo.forms());
        for (DictVO.WordForm f : extra) {
            if (!merged.contains(f)) {
                merged.add(f);
            }
        }
        merged.sort(java.util.Comparator.comparingInt((DictVO.WordForm f) -> labelOrder(f.label())));
        return new DictVO(vo.provider(), vo.word(), vo.lemma(), vo.uk(), vo.us(),
                vo.senses(), vo.web(), vo.example(), merged, vo.source());
    }

    /** 原形词条的词形变化（p/d/i/3/s/r/t），查询失败静默返回空 */
    private List<DictVO.WordForm> formsOfLemma(Connection conn, String lemma) {
        String l = lemma == null ? "" : lemma.trim();
        if (l.isEmpty()) {
            return List.of();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT exchange FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
            String lower = l.toLowerCase(Locale.ROOT);
            for (String cand : lower.equals(l) ? new String[]{l} : new String[]{l, lower}) {
                ps.setString(1, cand);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        List<DictVO.WordForm> forms = parseForms(rs.getString(1));
                        if (!forms.isEmpty()) {
                            return forms;
                        }
                    }
                }
            }
        } catch (Exception e) {
            /* 补查失败不影响主结果 */
        }
        return List.of();
    }

    /** 屈折还原候选（排除命中词头）逐个查词形，兜底 exchange 缺 0: 代号的脏数据 */
    private List<DictVO.WordForm> formsFromInflections(Connection conn, String word, String served) {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT exchange FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
            for (String cand : DictSqliteSupport.wordCandidates(word)) {
                if (cand.equalsIgnoreCase(served)) {
                    continue;
                }
                ps.setString(1, cand);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        List<DictVO.WordForm> forms = parseForms(rs.getString(1));
                        if (!forms.isEmpty()) {
                            return forms;
                        }
                    }
                }
            }
        } catch (Exception e) {
            /* 补查失败不影响主结果 */
        }
        return List.of();
    }

    /** 候选词依次查询（原词 + 小写 + 常见屈折还原） */
    private DictVO queryCandidates(PreparedStatement ps, String dictName, String word) throws Exception {
        return queryCandidates(ps, dictName, word, null);
    }

    private DictVO queryCandidates(PreparedStatement ps, String dictName, String word, String[] servedWord) throws Exception {
        List<String> candidates = DictSqliteSupport.wordCandidates(word);
        if (candidates.isEmpty()) {
            return null;
        }
        for (String cand : candidates) {
            ps.setString(1, cand);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    if (servedWord != null) {
                        servedWord[0] = rs.getString(1);
                    }
                    return buildDictVO(dictName, rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5));
                }
            }
        }
        return null;
    }

    /** ECDICT exchange 词形代号 → 展示标签（0:原形在头部单独展示、1:变换列表冗余，均不入词形区）；Map 迭代序即展示序 */
    private static final Map<String, String> EXCHANGE_LABELS = new java.util.LinkedHashMap<>() {{
        put("p", "过去式");
        put("d", "过去分词");
        put("i", "现在分词");
        put("3", "第三人称单数");
        put("s", "复数");
        put("r", "比较级");
        put("t", "最高级");
    }};

    private static int labelOrder(String label) {
        int i = 0;
        for (String l : EXCHANGE_LABELS.values()) {
            if (l.equals(label)) return i;
            i++;
        }
        return Integer.MAX_VALUE;
    }

    /** 解析 exchange（形如 "p:scrolled/d:scrolled/i:scrolling/3:scrolls/0:scroll"）为按固定顺序的词形列表 */
    private static List<DictVO.WordForm> parseForms(String exchange) {
        if (exchange == null || exchange.isBlank()) {
            return List.of();
        }
        List<DictVO.WordForm> forms = new ArrayList<>();
        for (String part : exchange.split("/")) {
            int i = part.indexOf(':');
            if (i <= 0) continue;
            String label = EXCHANGE_LABELS.get(part.substring(0, i));
            String w = part.substring(i + 1).trim();
            if (label != null && !w.isEmpty()) {
                forms.add(new DictVO.WordForm(label, w));
            }
        }
        forms.sort(java.util.Comparator.comparingInt((DictVO.WordForm f) -> labelOrder(f.label())));
        return forms;
    }

    private static DictVO buildDictVO(String dictName, String word, String phonetic, String usPhonetic,
                                      String translation, String exchange) {
        List<DictVO.Sense> senses = new ArrayList<>();
        if (translation != null && !translation.isBlank()) {
            // ECDICT 词典的行分隔是字面反斜杠加 n，先归一为真实换行再逐行拆
            for (String line : translation.replace("\\n", "\n").split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || senses.size() >= 8) continue;
                // 行形如 "n. 雨"：首个 "x." 前缀拆词性
                if (t.length() > 2 && t.charAt(1) == '.' && Character.isLetter(t.charAt(0))) {
                    senses.add(new DictVO.Sense(t.substring(0, 2), t.substring(2).trim()));
                } else {
                    senses.add(new DictVO.Sense("", t));
                }
            }
        }
        if (senses.isEmpty()) {
            return null;
        }
        String lemma = "";
        if (exchange != null && !exchange.isBlank()) {
            for (String part : exchange.split("/")) {
                if (part.startsWith("0:")) {
                    lemma = part.substring(2).trim();
                    break;
                }
            }
        }
        return new DictVO("dict", word, lemma.equals(word) || lemma.isEmpty() ? "" : lemma,
                phonetic == null ? "" : phonetic.trim(), usPhonetic == null ? "" : usPhonetic.trim(),
                senses, List.of(), null, parseForms(exchange), dictName);
    }

    private List<String> cmuUrls() {
        return List.of(
                "https://gh-proxy.com/https://raw.githubusercontent.com/cmusphinx/cmudict/master/cmudict.dict",
                "https://ghproxy.net/https://raw.githubusercontent.com/cmusphinx/cmudict/master/cmudict.dict",
                "https://raw.githubusercontent.com/cmusphinx/cmudict/master/cmudict.dict");
    }

    /** 下载 CMU 发音词典 → word(小写) → 美式 IPA；失败返回 null（查词自愈仍兜底） */
    private Map<String, String> downloadCmuMap() {
        for (String url : cmuUrls()) {
            try {
                HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", "vid2note")
                        .timeout(java.time.Duration.ofMinutes(5))
                        .GET().build();
                HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (resp.statusCode() != 200) {
                    throw new IllegalStateException("HTTP " + resp.statusCode());
                }
                Map<String, String> map = new java.util.HashMap<>();
                try (BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isBlank() || line.startsWith(";;;")) continue;
                        String[] parts = line.trim().split("\\s+");
                        if (parts.length < 2) continue;
                        String word = parts[0].toLowerCase(Locale.ROOT);
                        // 变体 (1)/(2) 去后缀，只保留首个发音
                        int paren = word.indexOf('(');
                        if (paren > 0) word = word.substring(0, paren);
                        if (map.containsKey(word)) continue;
                        String ipa = DictPhonetics.arpabetToIpa(new ArrayList<>(List.of(parts).subList(1, parts.length)));
                        if (!ipa.isEmpty()) map.put(word, ipa);
                    }
                }
                if (map.size() > 100000) {
                    log.info("CMU 美式发音词典加载完成: {} 词", map.size());
                    return map;
                }
            } catch (Exception e) {
                log.warn("CMU 词典源失败（尝试下一个）: {} -> {}", url, e.getMessage());
            }
        }
        return null;
    }

    /**
     * 存量词典回填美式音标：ECDICT 已导入但未合并 CMU 时，逐词 UPDATE us_phonetic（一次后台任务，标记文件防重跑）。
     */
    private void backfillCmuIfNeeded() {
        try {
            Path db = builtinDbPath();
            Path marker = db.resolveSibling("cmu-merged.flag");
            if (!Files.exists(db) || Files.exists(marker)) {
                return;
            }
            Map<String, String> cmu = downloadCmuMap();
            if (cmu == null) {
                return; // 下次启动再试
            }
            int updated = 0;
            try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db))) {
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA journal_mode=WAL");
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE entries SET us_phonetic = ? WHERE word = ? COLLATE NOCASE "
                                + "AND (us_phonetic IS NULL OR us_phonetic = '')")) {
                    int inBatch = 0;
                    for (Map.Entry<String, String> e : cmu.entrySet()) {
                        ps.setString(1, e.getValue());
                        ps.setString(2, e.getKey());
                        ps.addBatch();
                        if (++inBatch >= BATCH) {
                            updated += java.util.Arrays.stream(ps.executeBatch()).sum();
                            inBatch = 0;
                        }
                    }
                    if (inBatch > 0) {
                        updated += java.util.Arrays.stream(ps.executeBatch()).sum();
                    }
                }
            }
            Files.writeString(marker, String.valueOf(updated));
            log.info("CMU 美式音标回填完成: 更新 {} 词", updated);
        } catch (Exception e) {
            log.warn("CMU 回填失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /** 启动后延迟触发存量维护：音标清洗 → CMU 重音归位重写 → CMU 缺失回填（各自带标记，幂等） */
    @jakarta.annotation.PostConstruct
    public void scheduleBuiltinMaintenance() {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(25_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            cleanupBuiltinPhoneticsIfNeeded();
            restressCmuIfNeeded();
            backfillCmuIfNeeded();
        }, "dict-maintenance");
        t.setDaemon(true);
        t.start();
    }

    // ================= 存量音标清洗（一次性，带标记防重跑） =================

    /**
     * 一次性清洗内置词典音标：记法归一（normalizePhonetic）+ 脏多读音格式清理。
     * 首次清洗前落一份 .bak-clean 备份（v1 前的原始数据，只备一次）；标记文件记录改写条数。
     * 规则迭代时递增版本号（v2：补 , 次重音、^ 音节界；v3：补 ", " 与 ",," 变体分隔、长度符后 , 次重音；
     * v4：补 ",-" 与 ",'" 变体分隔。反斜杠等源数据损坏不清洗，保持原样）。
     */
    private void cleanupBuiltinPhoneticsIfNeeded() {
        try {
            Path db = builtinDbPath();
            Path marker = db.resolveSibling("phonetic-cleaned-4.flag");
            if (!Files.exists(db) || Files.exists(marker)) {
                return;
            }
            Path backup = db.resolveSibling("ECDICT.db.bak-clean");
            if (!Files.exists(backup)) {
                try {
                    Files.copy(db, backup, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception e) {
                    log.warn("音标清洗备份失败（继续不阻断）: {}", e.getMessage());
                }
            }
            int uk = cleanPhoneticColumn(db, "phonetic", true);
            int us = cleanPhoneticColumn(db, "us_phonetic", false);
            Files.writeString(marker, uk + "/" + us);
            log.info("内置词典音标清洗完成: 英式改写 {} 条, 美式改写 {} 条", uk, us);
        } catch (Exception e) {
            log.warn("内置词典音标清洗失败（下次启动重试）: {}", e.getMessage());
        }
    }

    /** 按词序分页清洗一列音标（读写分页错开，避免同连接扫表与更新互相干扰），返回改写条数 */
    private int cleanPhoneticColumn(Path db, String column, boolean british) throws Exception {
        int fixed = 0;
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db))) {
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
            }
            String last = "";
            while (true) {
                List<Object[]> buf = new ArrayList<>();
                int scanned;
                try (PreparedStatement sel = conn.prepareStatement(
                        "SELECT word, " + column + " FROM entries WHERE word > ? COLLATE NOCASE AND " + column
                                + " IS NOT NULL AND " + column + " != '' ORDER BY word COLLATE NOCASE LIMIT 20000")) {
                    sel.setString(1, last);
                    try (ResultSet rs = sel.executeQuery()) {
                        scanned = 0;
                        while (rs.next()) {
                            scanned++;
                            last = rs.getString(1);
                            String orig = rs.getString(2);
                            String norm = DictPhonetics.normalizePhonetic(orig, british);
                            if (!norm.equals(orig) && !norm.isBlank()) {
                                buf.add(new Object[]{norm, last});
                            }
                        }
                    }
                }
                if (!buf.isEmpty()) {
                    try (PreparedStatement upd = conn.prepareStatement(
                            "UPDATE entries SET " + column + " = ? WHERE word = ? COLLATE NOCASE")) {
                        for (Object[] u : buf) {
                            upd.setString(1, (String) u[0]);
                            upd.setString(2, (String) u[1]);
                            upd.addBatch();
                        }
                        fixed += (int) java.util.Arrays.stream(upd.executeBatch()).sum();
                    }
                }
                if (scanned < 20000) {
                    break;
                }
            }
        }
        return fixed;
    }

    /** 一次性按新转换重写 CMU 美式音标（重音符归位到音节首），CMU 覆盖到的词全部刷新 */
    private void restressCmuIfNeeded() {
        try {
            Path db = builtinDbPath();
            Path marker = db.resolveSibling("cmu-restress.flag");
            if (!Files.exists(db) || Files.exists(marker)) {
                return;
            }
            Map<String, String> cmu = downloadCmuMap();
            if (cmu == null) {
                return; // CMU 源不可达，下次启动再试
            }
            long updated = 0;
            try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db))) {
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA journal_mode=WAL");
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE entries SET us_phonetic = ? WHERE word = ? COLLATE NOCASE")) {
                    int inBatch = 0;
                    for (Map.Entry<String, String> e : cmu.entrySet()) {
                        ps.setString(1, e.getValue());
                        ps.setString(2, e.getKey());
                        ps.addBatch();
                        if (++inBatch >= BATCH) {
                            updated += java.util.Arrays.stream(ps.executeBatch()).sum();
                            inBatch = 0;
                        }
                    }
                    if (inBatch > 0) {
                        updated += java.util.Arrays.stream(ps.executeBatch()).sum();
                    }
                }
            }
            Files.writeString(marker, String.valueOf(updated));
            log.info("CMU 美式音标重音归位重写完成: {} 词", updated);
        } catch (Exception e) {
            log.warn("CMU 音标重写失败（下次启动重试）: {}", e.getMessage());
        }
    }

    // ================= 音标补齐（自愈） =================

    private static final String PHONIC_PROMPT = """
            你是 IPA 音标引擎。给出英文单词的英式与美式音标（IPA，均不含斜杠），\
            输出严格的 JSON（禁止任何其他文字），格式：{"uk":"英式音标","us":"美式音标"}。\
            美式音标必须体现美式发音特点（如 r 化）。""";

    /**
     * 词条缺英/美音标时入队后台补齐：LLM 生成 → 写回词典 SQLite（us_phonetic 列，缺 uk 一并补）。
     * 当前查词立即返回（缺什么先显示什么），同一词再次查词即齐全。
     */
    public void enqueuePhoneticEnrichment(long userId, String dbPath, String servedWord) {
        if (dbPath == null || servedWord == null || servedWord.isBlank()) {
            return;
        }
        String key = dbPath + "|" + servedWord.toLowerCase(Locale.ROOT);
        if (!phonicPending.add(key)) {
            return;
        }
        importPool.submit(() -> {
            try {
                enrichPhonetics(userId, dbPath, servedWord);
            } catch (Exception e) {
                log.warn("音标补齐失败（下次查词重试）: {} -> {}", servedWord, e.getMessage());
            } finally {
                phonicPending.remove(key);
            }
        });
    }

    private void enrichPhonetics(long userId, String dbPath, String word) throws Exception {
        UserProvider p = providerService.active(userId, ProviderService.KIND_LLM);
        if (p == null) {
            return;
        }
        // 音标补齐是极简任务（输出 20 字符 JSON），跳过深度思考可从 ~90s 降到秒级；
        // 不支持 thinking 参数的模型返回参数错误 → 降级为普通调用
        List<LlmClient.ChatMessage> msgs = List.of(
                LlmClient.ChatMessage.system(PHONIC_PROMPT), LlmClient.ChatMessage.user(word));
        String content;
        try {
            content = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(), msgs, 120, true);
        } catch (Exception e) {
            content = llmClient.chatDirect(p.getBaseUrl(), providerService.decryptKey(p), p.getModel(), msgs, 120, false);
        }
        // 解析 JSON（剥围栏）并做白名单校验：LLM 偶发幻觉输出（汉字/乱码/超长）直接丢弃该侧，
        // 防止错误音标永久写进共享词典库
        String json = content == null ? "" : content.trim();
        int l = json.indexOf('{');
        int r = json.lastIndexOf('}');
        if (l < 0 || r <= l) {
            return;
        }
        com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json.substring(l, r + 1));
        String uk = DictPhonetics.normalizePhonetic(n.path("uk").asText(""), true);
        if (!DictPhonetics.isValidIpa(uk)) {
            uk = "";
        }
        String us = DictPhonetics.normalizePhonetic(n.path("us").asText(""), false);
        if (!DictPhonetics.isValidIpa(us)) {
            us = "";
        }
        if (uk.isEmpty() && us.isEmpty()) {
            log.warn("音标补齐输出未通过校验，丢弃: {} -> {}", word, json.substring(l, Math.min(r + 1, l + 120)));
            return;
        }
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(dbPath))) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE entries SET phonetic = CASE WHEN phonetic IS NULL OR phonetic = '' THEN ? ELSE phonetic END, "
                            + "us_phonetic = CASE WHEN us_phonetic IS NULL OR us_phonetic = '' THEN ? ELSE us_phonetic END "
                            + "WHERE word = ? COLLATE NOCASE")) {
                ps.setString(1, uk);
                ps.setString(2, us);
                ps.setString(3, word);
                ps.executeUpdate();
            }
        }
        log.info("音标补齐完成: {} uk={} us={}", word, uk, us);
    }

    /** 音标补齐只在有启用 LLM 时可用；不猜测用户，由查词请求方传入 userId */


    // ================= 下载与导入 =================

    private void downloadAndImportBuiltin(Path db) throws Exception {
        Files.createDirectories(db.getParent());
        List<String> urls = builtinUrls();
        Exception last = null;
        for (String url : urls) {
            try {
                log.info("下载内置词典: {}", url);
                HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", "vid2note")
                        .timeout(java.time.Duration.ofMinutes(10))
                        .GET().build();
                HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (resp.statusCode() != 200) {
                    throw new IllegalStateException("HTTP " + resp.statusCode());
                }
                long count;
                // 内置词典导入同时合并 CMU 美式音标（BSD 可商用）
                Map<String, String> cmu = downloadCmuMap();
                if (url.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    try (ZipInputStream zis = new ZipInputStream(resp.body(), StandardCharsets.UTF_8)) {
                        ZipEntry entry;
                        count = -1;
                        Path tmpCsv = db.resolveSibling("ECDICT.import.csv");
                        boolean found = false;
                        while ((entry = zis.getNextEntry()) != null) {
                            if (entry.isDirectory() || !entry.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) continue;
                            Files.copy(zis, tmpCsv, StandardCopyOption.REPLACE_EXISTING);
                            found = true;
                            break;
                        }
                        if (!found) throw new IllegalStateException("压缩包中没有 CSV");
                        try (InputStream in = Files.newInputStream(tmpCsv)) {
                            count = importCsvToSqlite(in, db, cmu);
                        } finally {
                            Files.deleteIfExists(tmpCsv);
                        }
                    }
                } else {
                    count = importCsvToSqlite(resp.body(), db, cmu);
                }
                if (count <= 0) throw new IllegalStateException("词典数据为空");
                // 新导入的库已含 CMU 音标，写标记避免启动回填重跑
                try {
                    Files.writeString(db.resolveSibling("cmu-merged.flag"), String.valueOf(count));
                } catch (Exception ignore) {
                    // 标记写失败只影响回填重跑，无碍
                }
                return;
            } catch (Exception e) {
                last = e;
                log.warn("内置词典源失败（尝试下一个）: {} -> {}", url, e.getMessage());
            }
        }
        throw new IllegalStateException("所有下载源均失败，最后一个错误：" + (last == null ? "未知" : last.getMessage()));
    }

    private List<String> builtinUrls() {
        List<String> urls = props.getLearn() != null && props.getLearn().getDictDownloadUrls() != null
                && !props.getLearn().getDictDownloadUrls().isEmpty()
                ? props.getLearn().getDictDownloadUrls()
                : new ArrayList<>(List.of(
                        // 仓库 raw 文件（约 66MB，77 万词，MIT）：镜像优先，直连兜底
                        "https://ghproxy.net/https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv",
                        "https://gh-proxy.com/https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv",
                        "https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv"));
        return urls;
    }

    /** CSV（流）导入 SQLite：ECDICT 表头或最简 word,phonetic,translation；返回词条数 */
    private long importCsvToSqlite(Path csv, Path db, Map<String, String> cmu) throws Exception {
        try (InputStream in = Files.newInputStream(csv)) {
            return importCsvToSqlite(in, db, cmu);
        }
    }

    private long importCsvToSqlite(InputStream in, Path db, Map<String, String> cmu) throws Exception {
        Path tmp = db.resolveSibling(db.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        long count = 0;
        try (BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
             Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(tmp))) {
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=OFF");
                st.execute("PRAGMA synchronous=OFF");
                st.execute("CREATE TABLE IF NOT EXISTS entries(word TEXT PRIMARY KEY COLLATE NOCASE, phonetic TEXT, us_phonetic TEXT, translation TEXT, exchange TEXT, "
                    + "bnc INTEGER, frq INTEGER, tags TEXT)");
            }
            String header = reader.readLine();
            if (header == null) {
                throw new IllegalStateException("词典文件为空");
            }
            int iWord = 0;
            int iPhon = 1;
            int iTrans = 2;
            int iExch = 3;
            int iBnc = -1;
            int iFrq = -1;
            int iTag = -1;
            String[] cols = DictSqliteSupport.parseCsvLine(header).toArray(new String[0]);
            for (int i = 0; i < cols.length; i++) {
                String c = cols[i].trim().toLowerCase(Locale.ROOT);
                switch (c) {
                    case "word" -> iWord = i;
                    case "phonetic" -> iPhon = i;
                    case "translation" -> iTrans = i;
                    case "exchange" -> iExch = i;
                    case "bnc" -> iBnc = i;
                    case "frq" -> iFrq = i;
                    case "tag" -> iTag = i;
                    default -> { }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR IGNORE INTO entries(word, phonetic, us_phonetic, translation, exchange, bnc, frq, tags) VALUES(?,?,?,?,?,?,?,?)")) {
                String line;
                int inBatch = 0;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    List<String> f = DictSqliteSupport.parseCsvLine(line);
                    if (f.size() <= iWord) continue;
                    String word = f.get(iWord).trim();
                    String translation = iTrans < f.size() ? f.get(iTrans) : null;
                    if (word.isEmpty() || translation == null || translation.isBlank()) continue;
                    ps.setString(1, word);
                    ps.setString(2, iPhon < f.size() ? f.get(iPhon) : null);
                    // 美式音标：CMU 合并（导入时一次性带上，缺的靠查词自愈补齐）
                    ps.setString(3, cmu == null ? null : cmu.get(word.toLowerCase(Locale.ROOT)));
                    ps.setString(4, translation);
                    ps.setString(5, iExch < f.size() ? f.get(iExch) : null);
                    // 词频列（难度定级用）：bnc=BNC 语料排名 / frq=当代语料排名 / tags=考纲标签（空格分隔）
                    Integer bnc = iBnc >= 0 && iBnc < f.size() ? DictSqliteSupport.tryParseInt(f.get(iBnc)) : null;
                    Integer frq = iFrq >= 0 && iFrq < f.size() ? DictSqliteSupport.tryParseInt(f.get(iFrq)) : null;
                    String tags = iTag >= 0 && iTag < f.size() ? f.get(iTag).trim() : null;
                    if (bnc == null) ps.setNull(6, java.sql.Types.INTEGER); else ps.setInt(6, bnc);
                    if (frq == null) ps.setNull(7, java.sql.Types.INTEGER); else ps.setInt(7, frq);
                    ps.setString(8, tags == null || tags.isEmpty() ? null : tags);
                    ps.addBatch();
                    inBatch++;
                    if (inBatch >= BATCH) {
                        count += java.util.Arrays.stream(ps.executeBatch()).sum();
                        inBatch = 0;
                    }
                }
                if (inBatch > 0) {
                    count += java.util.Arrays.stream(ps.executeBatch()).sum();
                }
            }
        }
        Files.move(tmp, db, StandardCopyOption.REPLACE_EXISTING);
        return count;
    }

    public long countEntries(Path db) {
        if (!Files.exists(db)) return 0;
        try (Connection conn = DriverManager.getConnection(DictSqliteSupport.sqliteUrl(db));
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM entries")) {
            rs.next();
            return rs.getLong(1);
        } catch (Exception e) {
            return 0;
        }
    }

    public Path builtinDbPath() {
        return dictsRoot().resolve("ECDICT.db");
    }

    private Path userDictDir(long userId) {
        return dictsRoot().resolve(String.valueOf(userId));
    }

    /** 词典目录：文件根目录（data/files）的同级 dicts 目录（data/dicts），不占用户配额 */
    public Path dictsRoot() {
        return Path.of(props.getFile().getRoot()).toAbsolutePath().normalize().getParent().resolve("dicts");
    }

    public int nextSortOrder(long userId) {
        return list(userId).stream().map(LearnDict::getSortOrder).filter(java.util.Objects::nonNull)
                .max(Integer::compareTo).orElse(0) + 1;
    }

    private void upsert(LearnDict row) {
        if (row.getId() == null) {
            row.setCreatedAt(LocalDateTime.now());
            mapper.insert(row);
        } else {
            mapper.updateById(row);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
