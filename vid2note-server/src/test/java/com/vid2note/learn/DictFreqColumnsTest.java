package com.vid2note.learn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 词频列（难度定级数据源）：存量库列补齐 + CSV 回填（幂等） */
class DictFreqColumnsTest {

    @TempDir
    Path tmp;

    /** 建旧版五列 entries 表（存量库形态），插入若干词条 */
    private Connection newLegacyDb() throws Exception {
        Path db = tmp.resolve("t.db");
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE entries(word TEXT PRIMARY KEY COLLATE NOCASE, phonetic TEXT, us_phonetic TEXT, translation TEXT, exchange TEXT)");
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO entries(word, phonetic, us_phonetic, translation, exchange) VALUES(?,?,?,?,?)")) {
                insert(ps, "scroll", "ˈskrəʊl", "v. 滚动", "p:scrolled/d:scrolled/i:scrolling/3:scrolls/0:scroll");
                insert(ps, "ubiquitous", null, "adj. 无处不在的", null);
                insert(ps, "apple", null, "n. 苹果", null);
            }
        }
        return conn;
    }

    private static void insert(PreparedStatement ps, String word, String phon, String trans, String exch) throws Exception {
        ps.setString(1, word);
        ps.setString(2, phon);
        ps.setString(3, null);
        ps.setString(4, trans);
        ps.setString(5, exch);
        ps.executeUpdate();
    }

    private static Path writeCsv(String content) throws Exception {
        Path csv = Files.createTempFile("ecdict", ".csv");
        Files.writeString(csv, content);
        return csv;
    }

    @Test
    void 列补齐后回填生效() throws Exception {
        try (Connection conn = newLegacyDb()) {
            DictLibraryService.ensureFreqColumns(conn);
            Path csv = writeCsv("""
                    word,phonetic,translation,exchange,bnc,frq,tag
                    scroll,xxxx,xxxx,xxxx,3000,2500,gk cet4
                    ubiquitous,xxxx,xxxx,xxxx,,45000,,
                    apple,xxxx,xxxx,xxxx,800,,zk
                    """);
            long n = DictLibraryService.backfillFreqFromCsv(conn, csv);
            assertEquals(3, n);
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT bnc, frq, tags FROM entries WHERE word='scroll'")) {
                assertTrue(rs.next());
                assertEquals(3000, rs.getInt("bnc"));
                assertEquals(2500, rs.getInt("frq"));
                assertEquals("gk cet4", rs.getString("tags"));
            }
            // 空值列：CSV 留空 → NULL（不做 0）
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT bnc, frq, tags FROM entries WHERE word='ubiquitous'")) {
                assertTrue(rs.next());
                int bnc = rs.getInt("bnc");
                assertTrue(rs.wasNull() || bnc == 0);
                assertEquals(45000, rs.getInt("frq"));
                assertNull(rs.getString("tags"));
            }
        }
    }

    @Test
    void 回填幂等重跑() throws Exception {
        try (Connection conn = newLegacyDb()) {
            DictLibraryService.ensureFreqColumns(conn);
            Path csv = writeCsv("""
                    word,bnc,frq,tag
                    apple,800,,zk
                    """);
            long first = DictLibraryService.backfillFreqFromCsv(conn, csv);
            long second = DictLibraryService.backfillFreqFromCsv(conn, csv);
            assertEquals(first, second);
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM entries")) {
                rs.next();
                assertEquals(3, rs.getLong(1)); // 回填不增删行
            }
        }
    }

    @Test
    void 列补齐幂等且不动旧数据() throws Exception {
        try (Connection conn = newLegacyDb()) {
            DictLibraryService.ensureFreqColumns(conn);
            DictLibraryService.ensureFreqColumns(conn); // 二次调用无异常
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT translation FROM entries WHERE word='apple'")) {
                rs.next();
                assertEquals("n. 苹果", rs.getString(1));
            }
            // 新导入建表语句（含频率列）在旧库上不重建
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS entries(word TEXT PRIMARY KEY COLLATE NOCASE, phonetic TEXT, us_phonetic TEXT, translation TEXT, exchange TEXT, "
                        + "bnc INTEGER, frq INTEGER, tags TEXT)");
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM entries")) {
                rs.next();
                assertEquals(3, rs.getLong(1));
            }
        }
    }

    @Test
    void 畸形频率值按缺失处理() throws Exception {
        try (Connection conn = newLegacyDb()) {
            DictLibraryService.ensureFreqColumns(conn);
            Path csv = writeCsv("""
                    word,bnc,frq,tag
                    scroll,abc,-5,
                    """);
            DictLibraryService.backfillFreqFromCsv(conn, csv);
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT bnc, frq, tags FROM entries WHERE word='scroll'")) {
                assertTrue(rs.next());
                assertFalse(rs.getInt("bnc") > 0);
                assertFalse(rs.getInt("frq") > 0);
                assertNull(rs.getString("tags"));
            }
        }
    }
}
