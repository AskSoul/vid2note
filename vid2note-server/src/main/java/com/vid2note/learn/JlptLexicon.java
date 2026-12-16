package com.vid2note.learn;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * JLPT 词表（#38 日语试点，2026-12-15）：expression/reading → N5..N1 的离线索引。
 * <p>
 * 词表来自社区维护的 JLPT 分级（{@code dict/JLPT_wordlist.tsv}，MIT，非官方判定），
 * 仅用于「日语难度估算」——与英文 CEFR-J 词表覆盖率判级同思路（docs/07）：
 * 覆盖率取累计 85% 所在档，再做语速/句长/填充词修正。找不到的词按 OOV 剔除，不计入分子分母。
 * <p>
 * 同一词形可能有多个读音（如 今日=きょう/こんにち），按 (expression, reading) 精确命中；
 * 读音缺失时退回 expression 的最易档（避免把常用读音误判成难档）。
 */
@Component
public class JlptLexicon {

    private static final Logger log = LoggerFactory.getLogger(JlptLexicon.class);

    /** rank：N5=1（最易）… N1=5（最难），与 LevelService 的 bands 下标一致 */
    public static final int MIN_RANK = 1;
    public static final int MAX_RANK = 5;

    private final Map<String, Integer> byWord = new HashMap<>();      // expr \0 reading → rank
    private final Map<String, Integer> bySurface = new HashMap<>();   // expr → 最易 rank
    private volatile boolean loaded;

    /** 当前词条数（测试/日志用） */
    public int size() {
        ensureLoaded();
        return bySurface.size();
    }

    /** 查词条等级：surface=原文词形、base=词典形、reading=片假名或平假名读音；未收录返回 null */
    public Integer rank(String surface, String base, String reading) {
        ensureLoaded();
        String rd = JaText.toHiragana(reading == null ? "" : reading).trim();
        String b = JaText.normalize(base);
        String s = JaText.normalize(surface);
        Integer r = rd.isEmpty() ? null : byWord.get(b + '\u0000' + rd);
        if (r == null && !rd.isEmpty()) {
            r = byWord.get(s + '\u0000' + rd);
        }
        if (r == null) {
            r = bySurface.get(b);
        }
        if (r == null) {
            r = bySurface.get(s);
        }
        return r;
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (this) {
            if (loaded) {
                return;
            }
            ClassPathResource res = new ClassPathResource("dict/JLPT_wordlist.tsv");
            int n = 0;
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(res.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("#")) {
                        continue;
                    }
                    String[] p = line.split("\t", -1);
                    if (p.length < 3) {
                        continue;
                    }
                    int rank = rankOf(p[2]);
                    if (rank == 0) {
                        continue;
                    }
                    String expr = JaText.normalize(p[0]);
                    String reading = JaText.toHiragana(p[1]).trim();
                    if (expr.isEmpty() || reading.isEmpty()) {
                        continue;
                    }
                    byWord.put(expr + '\u0000' + reading, rank);
                    bySurface.merge(expr, rank, Math::min);
                    n++;
                }
                log.info("JLPT 词表加载完成: {} 条（{} 词形）", n, bySurface.size());
            } catch (Exception e) {
                log.warn("JLPT 词表加载失败，日语判级将跳过: {}", e.toString());
            }
            loaded = true;
        }
    }

    private static int rankOf(String level) {
        return switch (level.trim().toUpperCase()) {
            case "N5" -> 1;
            case "N4" -> 2;
            case "N3" -> 3;
            case "N2" -> 4;
            case "N1" -> 5;
            default -> 0;
        };
    }
}
