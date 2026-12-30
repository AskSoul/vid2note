package com.vid2note.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 建表脚本一致性测试（2026-12-28）：
 * (a) src/main/resources/sql/schema.sql 与仓库根 deploy/mysql/init.sql 逐字节相同；
 * (b) schema-sqlite.sql 用内存 SQLite 实际执行后取表/列，与 MySQL schema.sql 解析出的表/列集合一致。
 * 不连真实数据库、不新增依赖（sqlite-jdbc 已有）。
 */
class SchemaSqlConsistencyTest {

    private static final Pattern CREATE_TABLE = Pattern.compile(
            "CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(?:`([^`]+)`|([A-Za-z0-9_$]+))\\s*\\(",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> NON_COLUMN_KEYWORDS = Set.of(
            "PRIMARY", "KEY", "INDEX", "UNIQUE", "CONSTRAINT", "FOREIGN", "FULLTEXT", "SPATIAL", "CHECK");

    @Test
    void mysqlSchemaMatchesDeployInitScript() throws IOException {
        Path schema = moduleDir().resolve("src/main/resources/sql/schema.sql");
        Path init = moduleDir().resolve("../deploy/mysql/init.sql").normalize();
        assumeTrue(Files.isRegularFile(schema) && Files.isRegularFile(init),
                "缺少 schema.sql 或 deploy/mysql/init.sql，跳过");
        assertArrayEquals(Files.readAllBytes(init), Files.readAllBytes(schema),
                "deploy/mysql/init.sql 与 src/main/resources/sql/schema.sql 必须逐字节相同");
    }

    @Test
    void mysqlAndSqliteSchemaTablesAndColumnsMatch() throws Exception {
        Path mysqlPath = moduleDir().resolve("src/main/resources/sql/schema.sql");
        Path sqlitePath = moduleDir().resolve("src/main/resources/sql/schema-sqlite.sql");
        assumeTrue(Files.isRegularFile(mysqlPath) && Files.isRegularFile(sqlitePath),
                "缺少 schema.sql 或 schema-sqlite.sql，跳过");

        Map<String, Set<String>> mysql = parseMysqlSchema(Files.readString(mysqlPath));
        Map<String, Set<String>> sqlite = loadSqliteSchema(Files.readString(sqlitePath));
        assertFalse(mysql.isEmpty(), "未能从 MySQL schema.sql 解析出任何表");
        assertFalse(sqlite.isEmpty(), "未能从 SQLite schema-sqlite.sql 读取任何表");
        System.out.println("schema check: MySQL tables=" + mysql.size() + " columns="
                + mysql.values().stream().mapToInt(Set::size).sum() + "; SQLite tables=" + sqlite.size()
                + " columns=" + sqlite.values().stream().mapToInt(Set::size).sum());

        List<String> diffs = new ArrayList<>();
        Set<String> onlyMysql = new TreeSet<>(mysql.keySet());
        onlyMysql.removeAll(sqlite.keySet());
        Set<String> onlySqlite = new TreeSet<>(sqlite.keySet());
        onlySqlite.removeAll(mysql.keySet());
        if (!onlyMysql.isEmpty()) {
            diffs.add("仅 MySQL schema.sql 有表: " + onlyMysql);
        }
        if (!onlySqlite.isEmpty()) {
            diffs.add("仅 SQLite schema-sqlite.sql 有表: " + onlySqlite);
        }
        for (String table : new TreeSet<>(mysql.keySet())) {
            Set<String> sqliteCols = sqlite.get(table);
            if (sqliteCols == null) {
                continue;
            }
            Set<String> onlyM = new TreeSet<>(mysql.get(table));
            onlyM.removeAll(sqliteCols);
            Set<String> onlyS = new TreeSet<>(sqliteCols);
            onlyS.removeAll(mysql.get(table));
            if (!onlyM.isEmpty() || !onlyS.isEmpty()) {
                diffs.add("表 " + table + " 列不一致: 仅 MySQL=" + onlyM + "，仅 SQLite=" + onlyS);
            }
        }
        if (!diffs.isEmpty()) {
            String msg = "MySQL 与 SQLite 建表脚本不一致:\n" + String.join("\n", diffs)
                    + "\nMySQL 表数=" + mysql.size() + "，SQLite 表数=" + sqlite.size();
            System.err.println(msg);
            assertTrue(false, msg);
        }
        assertTrue(mysql.size() > 0 && sqlite.size() > 0);
    }

    /** 定位 vid2note-server 模块目录（兼容从模块目录或仓库根运行测试） */
    private static Path moduleDir() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p = cwd; p != null; p = p.getParent()) {
            if (Files.isRegularFile(p.resolve("src/main/resources/sql/schema.sql"))) {
                return p;
            }
            Path nested = p.resolve("vid2note-server");
            if (Files.isRegularFile(nested.resolve("src/main/resources/sql/schema.sql"))) {
                return nested;
            }
        }
        return cwd;
    }

    /** 解析 MySQL schema.sql：去掉注释后逐个 CREATE TABLE 提取列名（跳过 PRIMARY/KEY/UNIQUE/CONSTRAINT 等约束行） */
    static Map<String, Set<String>> parseMysqlSchema(String rawSql) {
        String sql = stripSqlComments(rawSql);
        Map<String, Set<String>> tables = new TreeMap<>();
        Matcher m = CREATE_TABLE.matcher(sql);
        while (m.find()) {
            String table = m.group(1) != null ? m.group(1) : m.group(2);
            int start = m.end();
            int end = findMatchingParen(sql, start);
            if (end < 0) {
                throw new IllegalStateException("未找到 CREATE TABLE " + table + " 的右括号");
            }
            String body = sql.substring(start, end);
            tables.put(unquoteIdent(table), parseMysqlColumns(body));
        }
        return tables;
    }

    private static int findMatchingParen(String sql, int bodyStart) {
        int depth = 1;
        boolean inSingle = false, inDouble = false, inBacktick = false;
        for (int i = bodyStart; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (inSingle) {
                if (c == '\\' && i + 1 < sql.length()) {
                    i++;
                } else if (c == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (inDouble) {
                if (c == '\\' && i + 1 < sql.length()) {
                    i++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inBacktick) {
                if (c == '`') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '`') {
                        i++;
                    } else {
                        inBacktick = false;
                    }
                }
                continue;
            }
            if (c == '\'') {
                inSingle = true;
            } else if (c == '"') {
                inDouble = true;
            } else if (c == '`') {
                inBacktick = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static Set<String> parseMysqlColumns(String body) {
        Set<String> cols = new TreeSet<>();
        for (String part : splitTopLevel(body)) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("`")) {
                int close = trimmed.indexOf('`', 1);
                if (close > 1) {
                    cols.add(trimmed.substring(1, close));
                }
                continue;
            }
            String first = trimmed.split("\\s+", 2)[0];
            if (NON_COLUMN_KEYWORDS.contains(first.toUpperCase(Locale.ROOT))) {
                continue;
            }
            cols.add(first);
        }
        return cols;
    }

    /** 按顶层逗号切分（忽略引号/反引号内与括号内的逗号） */
    private static List<String> splitTopLevel(String body) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int parenDepth = 0;
        boolean inSingle = false, inDouble = false, inBacktick = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (inSingle) {
                cur.append(c);
                if (c == '\\' && i + 1 < body.length()) {
                    cur.append(body.charAt(++i));
                } else if (c == '\'') {
                    if (i + 1 < body.length() && body.charAt(i + 1) == '\'') {
                        cur.append(body.charAt(++i));
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (inDouble) {
                cur.append(c);
                if (c == '\\' && i + 1 < body.length()) {
                    cur.append(body.charAt(++i));
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inBacktick) {
                cur.append(c);
                if (c == '`') {
                    if (i + 1 < body.length() && body.charAt(i + 1) == '`') {
                        cur.append(body.charAt(++i));
                    } else {
                        inBacktick = false;
                    }
                }
                continue;
            }
            if (c == '\'') {
                inSingle = true;
                cur.append(c);
            } else if (c == '"') {
                inDouble = true;
                cur.append(c);
            } else if (c == '`') {
                inBacktick = true;
                cur.append(c);
            } else if (c == '(') {
                parenDepth++;
                cur.append(c);
            } else if (c == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
                cur.append(c);
            } else if (c == ',' && parenDepth == 0) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            parts.add(cur.toString());
        }
        return parts;
    }

    /** 去掉 -- 行注释与 /* *\/ 块注释，保留字符串/引号内容 */
    static String stripSqlComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inSingle = false, inDouble = false, inBacktick = false;
        boolean inLineComment = false, inBlockComment = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : '\0';
            if (inLineComment) {
                if (c == '\n') {
                    inLineComment = false;
                    out.append(c);
                }
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                } else if (c == '\n') {
                    out.append(c);
                }
                continue;
            }
            if (inSingle) {
                out.append(c);
                if (c == '\\' && i + 1 < sql.length()) {
                    out.append(sql.charAt(++i));
                } else if (c == '\'') {
                    if (next == '\'') {
                        out.append(sql.charAt(++i));
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (inDouble) {
                out.append(c);
                if (c == '\\' && i + 1 < sql.length()) {
                    out.append(sql.charAt(++i));
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inBacktick) {
                out.append(c);
                if (c == '`') {
                    if (next == '`') {
                        out.append(sql.charAt(++i));
                    } else {
                        inBacktick = false;
                    }
                }
                continue;
            }
            if (c == '-' && next == '-') {
                inLineComment = true;
                i++;
            } else if (c == '/' && next == '*') {
                inBlockComment = true;
                i++;
            } else if (c == '\'') {
                inSingle = true;
                out.append(c);
            } else if (c == '"') {
                inDouble = true;
                out.append(c);
            } else if (c == '`') {
                inBacktick = true;
                out.append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String unquoteIdent(String name) {
        String s = name.trim();
        if (s.startsWith("`") && s.endsWith("`") && s.length() >= 2) {
            return s.substring(1, s.length() - 1).replace("``", "`");
        }
        return s;
    }

    /** 在内存 SQLite 执行 schema-sqlite.sql，读取非 sqlite_ 内部表的列集合 */
    static Map<String, Set<String>> loadSqliteSchema(String script) throws Exception {
        Map<String, Set<String>> tables = new LinkedHashMap<>();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = conn.createStatement()) {
            for (String stmt : splitSqlStatements(script)) {
                st.execute(stmt);
            }
            List<String> names = new ArrayList<>();
            try (ResultSet rs = st.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
            for (String table : names) {
                Set<String> cols = new TreeSet<>();
                String quoted = "\"" + table.replace("\"", "\"\"") + "\"";
                try (ResultSet rs = st.executeQuery("PRAGMA table_info(" + quoted + ")")) {
                    while (rs.next()) {
                        cols.add(rs.getString("name"));
                    }
                }
                tables.put(table, cols);
            }
        }
        return tables;
    }

    /** 切分 SQLite 脚本为可执行语句（尊重单/双引号、反引号与注释；忽略空语句） */
    private static List<String> splitSqlStatements(String sql) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false, inDouble = false, inBacktick = false, inLine = false, inBlock = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : '\0';
            if (inLine) {
                if (c == '\n') {
                    inLine = false;
                    cur.append(c);
                }
                continue;
            }
            if (inBlock) {
                if (c == '*' && next == '/') {
                    inBlock = false;
                    i++;
                }
                continue;
            }
            if (inSingle) {
                cur.append(c);
                if (c == '\'') {
                    if (next == '\'') {
                        cur.append(sql.charAt(++i));
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (inDouble) {
                cur.append(c);
                if (c == '"') {
                    if (next == '"') {
                        cur.append(sql.charAt(++i));
                    } else {
                        inDouble = false;
                    }
                }
                continue;
            }
            if (inBacktick) {
                cur.append(c);
                if (c == '`') {
                    if (next == '`') {
                        cur.append(sql.charAt(++i));
                    } else {
                        inBacktick = false;
                    }
                }
                continue;
            }
            if (c == '-' && next == '-') {
                inLine = true;
                i++;
            } else if (c == '/' && next == '*') {
                inBlock = true;
                i++;
            } else if (c == '\'') {
                inSingle = true;
                cur.append(c);
            } else if (c == '"') {
                inDouble = true;
                cur.append(c);
            } else if (c == '`') {
                inBacktick = true;
                cur.append(c);
            } else if (c == ';') {
                String stmt = cur.toString().trim();
                if (!stmt.isEmpty()) {
                    out.add(stmt);
                }
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) {
            out.add(tail);
        }
        return out;
    }
}
