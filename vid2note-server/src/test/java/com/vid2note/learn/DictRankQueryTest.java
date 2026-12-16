package com.vid2note.learn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 词频候选查询（难度定级）：缩写展开 + 有频率信息行优先（ECDICT 屈折形行 bnc/frq 全空问题） */
class DictRankQueryTest {

    @TempDir
    Path tmp;

    private Connection db() throws Exception {
        Path db = tmp.resolve("t" + System.nanoTime() + ".db");
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
        try (var st = conn.createStatement()) {
            st.execute("CREATE TABLE entries(word TEXT PRIMARY KEY COLLATE NOCASE, phonetic TEXT, us_phonetic TEXT, "
                    + "translation TEXT, exchange TEXT, bnc INTEGER, frq INTEGER, tags TEXT)");
            insert(conn, "it's", null, null, null, null);
            insert(conn, "it", 9, 10, "zk gk", null);
            insert(conn, "has", null, null, null, "1:3/0:have");
            insert(conn, "ha", 5000, null, null, null);
            insert(conn, "don't", null, null, null, null);
            insert(conn, "do", 60, 55, "zk gk", null);
            insert(conn, "gonna", null, null, null, null);
        }
        return conn;
    }

    private static void insert(Connection conn, String word, Integer bnc, Integer frq, String tags, String exch) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO entries(word, phonetic, us_phonetic, translation, exchange, bnc, frq, tags) VALUES(?,?,?,?,?,?,?,?)")) {
            ps.setString(1, word);
            ps.setString(2, null);
            ps.setString(3, null);
            ps.setString(4, "x");
            ps.setString(5, exch);
            if (bnc == null) ps.setNull(6, java.sql.Types.INTEGER); else ps.setInt(6, bnc);
            if (frq == null) ps.setNull(7, java.sql.Types.INTEGER); else ps.setInt(7, frq);
            ps.setString(8, tags);
            ps.executeUpdate();
        }
    }

    @Test
    void 缩写取到有频率信息的原形() throws Exception {
        try (Connection conn = db();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT word, exchange, bnc, frq, tags FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
            // it's 行存在但无信息 → 候选 it（bnc 9）有信息 → 返回 it 行
            DictLibraryService.RankRow r = DictLibraryService.rankQuery(ps, "it's");
            assertNotNull(r);
            assertEquals("it", r.word());
            assertEquals(9, r.bnc());
            // don't → 缩写展开 do
            DictLibraryService.RankRow d = DictLibraryService.rankQuery(ps, "don't");
            assertNotNull(d);
            assertEquals("do", d.word());
            // gonna 无任何信息行 → 返回首行兜底（exchange 0: 由 LevelService 跟进）
            DictLibraryService.RankRow g = DictLibraryService.rankQuery(ps, "gonna");
            assertNotNull(g);
            assertEquals("gonna", g.word());
            assertNull(g.bnc());
        }
    }

    @Test
    void 候选优先有信息行而非首行() throws Exception {
        try (Connection conn = db();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT word, exchange, bnc, frq, tags FROM entries WHERE word = ? COLLATE NOCASE LIMIT 1")) {
            // has 行无信息、ha 行有信息（rank 5000）：候选序 has→ha → 优先返回有信息的 ha
            // （has→have 的正确原形走 LevelService exchange 跟进；此层只保证不把无信息行当终局）
            DictLibraryService.RankRow r = DictLibraryService.rankQuery(ps, "has");
            assertNotNull(r);
            assertEquals("ha", r.word());
            assertEquals(5000, r.bnc());
        }
    }

    @Test
    void 缩写展开规则() {
        assertEquals(List.of("do"), DictLibraryService.contractionCandidates("don't"));
        assertEquals(List.of("can"), DictLibraryService.contractionCandidates("can't"));
        assertEquals(List.of("will"), DictLibraryService.contractionCandidates("won't"));
        assertEquals(List.of("you"), DictLibraryService.contractionCandidates("you're"));
        assertEquals(List.of("i"), DictLibraryService.contractionCandidates("i'm"));
        assertEquals(List.of("we"), DictLibraryService.contractionCandidates("we've"));
        assertTrue(DictLibraryService.contractionCandidates("it's").isEmpty()); // 's 由屈折规则处理
        assertTrue(DictLibraryService.contractionCandidates("hello").isEmpty());
    }
}
