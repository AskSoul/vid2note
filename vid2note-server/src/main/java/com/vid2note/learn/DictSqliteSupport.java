package com.vid2note.learn;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 词典 SQLite 索引支撑（2026-12-25 从 DictLibraryService 拆出）：
 * 连接串/只读连接、词频三列补齐与 CSV 回填、词频候选查询（含屈折/缩写展开）、CSV 行解析。
 * 全部为无状态静态方法，供 DictLibraryService 与 LevelService/单测直接使用。
 */
public final class DictSqliteSupport {

    private DictSqliteSupport() {
    }

    static final int BATCH = 4000;

    /** SQLite 连接串统一附 busy_timeout：词典维护线程/LLM 生成/查词自愈多写者并发时避免偶发 database is locked */
    static String sqliteUrl(Path db) {
        return "jdbc:sqlite:" + db + "?busy_timeout=10000";
    }

    static String sqliteUrl(String dbPath) {
        return "jdbc:sqlite:" + dbPath + "?busy_timeout=10000";
    }

    /** 只读连接（词典可被音标补齐写入，不再用 immutable，避免读到旧页） */
    static Connection openReadOnly(String dbPath) {
        if (dbPath == null || !Files.exists(Path.of(dbPath))) {
            return null;
        }
        try {
            java.net.URI uri = Path.of(dbPath).toUri();
            return DriverManager.getConnection("jdbc:sqlite:file:" + uri.getRawPath() + "?mode=ro&busy_timeout=10000");
        } catch (Exception e) {
            return null;
        }
    }

    // ================= 词频数据（难度定级 LevelService 数据源，2026-11-15） =================

    /** 词条频率信息（难度定级用）：exchange 供词头还原（0: 原形），bnc/frq=语料频率排名（NULL=无），tags=考纲标签（空格分隔） */
    public record RankRow(String word, String exchange, Integer bnc, Integer frq, String tag) {
    }

    /** 词频三列补齐（连接已就绪版，单测直接可用）：按 PRAGMA table_info 逐列检查后 ALTER */
    static void ensureFreqColumns(Connection conn) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(entries)")) {
            java.util.Set<String> have = new java.util.HashSet<>();
            while (rs.next()) {
                have.add(rs.getString("name").toLowerCase(Locale.ROOT));
            }
            for (String[] col : new String[][]{{"bnc", "INTEGER"}, {"frq", "INTEGER"}, {"tags", "TEXT"}}) {
                if (!have.contains(col[0])) {
                    try (Statement alt = conn.createStatement()) {
                        alt.execute("ALTER TABLE entries ADD COLUMN " + col[0] + " " + col[1]);
                    }
                }
            }
        }
    }

    /** 从 ECDICT CSV 流式回填词频三列：逐词 UPDATE（不重建表，translation/exchange 等现有数据不动）。
     *  返回更新行数；CSV 列缺失该词的频率时清为 NULL（保证重跑幂等一致） */
    static long backfillFreqFromCsv(Connection conn, Path csv) throws Exception {
        long updated = 0;
        try (BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(Files.newInputStream(csv), StandardCharsets.UTF_8));
             Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=OFF");
            st.execute("PRAGMA synchronous=OFF");
            String header = reader.readLine();
            if (header == null) {
                throw new IllegalStateException("词频源 CSV 为空");
            }
            int iWord = -1, iBnc = -1, iFrq = -1, iTag = -1;
            String[] cols = parseCsvLine(header).toArray(new String[0]);
            for (int i = 0; i < cols.length; i++) {
                String c = cols[i].trim().toLowerCase(Locale.ROOT);
                switch (c) {
                    case "word" -> iWord = i;
                    case "bnc" -> iBnc = i;
                    case "frq" -> iFrq = i;
                    case "tag" -> iTag = i;
                    default -> { }
                }
            }
            if (iWord < 0) {
                throw new IllegalStateException("词频源 CSV 缺 word 列");
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE entries SET bnc = ?, frq = ?, tags = ? WHERE word = ? COLLATE NOCASE")) {
                String line;
                int inBatch = 0;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    List<String> f = parseCsvLine(line);
                    if (f.size() <= iWord) continue;
                    Integer bnc = iBnc >= 0 && iBnc < f.size() ? tryParseInt(f.get(iBnc)) : null;
                    Integer frq = iFrq >= 0 && iFrq < f.size() ? tryParseInt(f.get(iFrq)) : null;
                    String tags = iTag >= 0 && iTag < f.size() ? f.get(iTag).trim() : null;
                    if (bnc == null) ps.setNull(1, java.sql.Types.INTEGER); else ps.setInt(1, bnc);
                    if (frq == null) ps.setNull(2, java.sql.Types.INTEGER); else ps.setInt(2, frq);
                    ps.setString(3, tags == null || tags.isEmpty() ? null : tags);
                    ps.setString(4, f.get(iWord).trim());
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
        return updated;
    }

    /**
     * 词频候选查询：原词 + 屈折还原 + 缩写展开依次试；首个「有频率信息」的行优先返回，
     * 全部无信息时退回首个命中行（exchange 0: 原形由 LevelService 二次跟进）。
     * 背景：ECDICT 屈折形/缩写词条（has、it's、things）行存在但 bnc/frq/tags 全空，
     * 首行即停会把超常用词误判 C2——has 候选里的 ha 之外还须跟进 exchange 0:have。
     */
    static RankRow rankQuery(PreparedStatement ps, String word) throws Exception {
        List<String> candidates = new ArrayList<>(wordCandidates(word));
        candidates.addAll(contractionCandidates(word));
        RankRow fallback = null;
        for (String cand : candidates) {
            ps.setString(1, cand);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    continue;
                }
                int bnc = rs.getInt("bnc");
                Integer bncVal = rs.wasNull() || bnc <= 0 ? null : bnc;
                int frq = rs.getInt("frq");
                Integer frqVal = rs.wasNull() || frq <= 0 ? null : frq;
                String tags = rs.getString("tags");
                RankRow row = new RankRow(rs.getString(1), rs.getString(2), bncVal, frqVal, tags);
                if (bncVal != null || frqVal != null || (tags != null && !tags.isBlank())) {
                    return row;
                }
                if (fallback == null) {
                    fallback = row;
                }
            }
        }
        return fallback;
    }

    /** 疑难不规则缩写映射（strip 后不成词的） */
    private static final Map<String, String> CONTRACTION_FIX = Map.of(
            "won't", "will", "can't", "can", "shan't", "shall");

    /**
     * 缩写展开候选（难度定级专用，查词路径不动）：it's→it、don't→do、you're→you、i'm→i、we've→we、
     * you'd→you。仅产级用——口语高频缩写在 ECDICT 无频率行且无 exchange，不展开则全部误判 C2。
     */
    static List<String> contractionCandidates(String word) {
        String w = word == null ? "" : word.trim().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (!w.contains("'")) {
            return out;
        }
        String fixed = CONTRACTION_FIX.get(w);
        if (fixed != null) {
            out.add(fixed);
            return out;
        }
        for (String suf : new String[]{"n't", "'re", "'ve", "'m", "'ll", "'d", "'"}) {
            if (w.endsWith(suf) && w.length() > suf.length()) {
                out.add(w.substring(0, w.length() - suf.length()));
            }
        }
        return out;
    }

    /** 原词 + 小写 + 常见屈折还原候选（'s/ies/es/s/ing/ed），查询与词形兜底共用 */
    static List<String> wordCandidates(String word) {
        String w = word == null ? "" : word.trim();
        List<String> candidates = new ArrayList<>();
        if (w.isEmpty()) {
            return candidates;
        }
        String lower = w.toLowerCase(Locale.ROOT);
        candidates.add(w);
        if (!lower.equals(w)) {
            candidates.add(lower);
        }
        if (lower.endsWith("'s") && lower.length() > 2) {
            candidates.add(lower.substring(0, lower.length() - 2));
        }
        if (lower.endsWith("ies") && lower.length() > 4) {
            candidates.add(lower.substring(0, lower.length() - 3) + "y");
        }
        if (lower.endsWith("es") && lower.length() > 3) {
            candidates.add(lower.substring(0, lower.length() - 2));
        }
        if (lower.endsWith("s") && !lower.endsWith("ss") && lower.length() > 2) {
            candidates.add(lower.substring(0, lower.length() - 1));
        }
        if (lower.endsWith("ing") && lower.length() > 5) {
            candidates.add(lower.substring(0, lower.length() - 3));
            candidates.add(lower.substring(0, lower.length() - 3) + "e");
        }
        if (lower.endsWith("ed") && lower.length() > 4) {
            candidates.add(lower.substring(0, lower.length() - 2));
            candidates.add(lower.substring(0, lower.length() - 1));
        }
        return candidates;
    }

    /** 简易 CSV 行解析：处理双引号包裹与转义（""），覆盖 ECDICT 的引号用法 */
    static List<String> parseCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    static Integer tryParseInt(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        try {
            int v = Integer.parseInt(t);
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
