package com.vid2note.learn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.learn.dto.DictVO;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 视频预生成词汇（vocab.json 产物）：转写完成后由流水线 VocabStep 用 LLM 批量生成。
 * 查词时优先命中本表（速度快、结果固定），未命中再走用户配置的查词来源。
 * 缓存按文件 mtime 失效（词汇/字幕重新生成后自动重载）。
 */
@Service
public class VocabService {

    private static final Logger log = LoggerFactory.getLogger(VocabService.class);

    /** taskId -> 缓存条目（含文件与 mtime，内容变更自动失效） */
    private final ConcurrentHashMap<Long, CacheEntry> cache = new ConcurrentHashMap<>();

    private record CacheEntry(String path, long mtime, Map<String, VocabEntry> idx) {
    }

    private final TaskService taskService;
    private final ObjectMapper om;

    public VocabService(TaskService taskService, ObjectMapper om) {
        this.taskService = taskService;
        this.om = om;
    }

    /** 词条：word=词头，lemma=原形，senses=词性释义，count=视频中出现次数 */
    public record VocabEntry(String word, String lemma, String uk, String us,
                             List<DictVO.Sense> senses, int count) {
    }

    public record VocabVO(String lang, List<VocabEntry> words) {
    }

    /** 读任务的预生成词汇（无产物/未生成返回 null） */
    public VocabVO vocabOf(long taskId) {
        VocabFile f = fileOf(taskId);
        if (f.words().isEmpty()) {
            return null;
        }
        return new VocabVO(f.lang(), f.words());
    }

    /** vocab.json 内容（#38：lang 随产物下发，英文/日语词汇页按语言渲染） */
    private record VocabFile(String lang, List<VocabEntry> words) {
    }

    private VocabFile fileOf(long taskId) {
        String path = taskService.artifactPathOf(taskId, TaskArtifact.VOCAB);
        if (path == null) {
            return new VocabFile("en", List.of());
        }
        try {
            JsonNode n = om.readTree(Path.of(path).toFile());
            String lang = n.path("lang").asText("").trim();
            List<VocabEntry> words = new ArrayList<>();
            for (JsonNode w : n.path("words")) {
                VocabEntry e = parseEntry(w);
                if (e != null) {
                    words.add(e);
                }
            }
            return new VocabFile(lang.isEmpty() ? "en" : lang, words);
        } catch (Exception e) {
            log.warn("vocab.json 读取失败: taskId={}", taskId, e);
            return new VocabFile("en", List.of());
        }
    }

    private VocabEntry parseEntry(JsonNode w) {
        List<DictVO.Sense> senses = new ArrayList<>();
        for (JsonNode s : w.path("senses")) {
            String def = s.path("def").asText("").trim();
            if (!def.isEmpty()) {
                senses.add(new DictVO.Sense(s.path("pos").asText("").trim(), def));
            }
        }
        String word = w.path("word").asText("").trim();
        if (word.isEmpty() || senses.isEmpty()) {
            return null;
        }
        return new VocabEntry(word, w.path("lemma").asText("").trim(),
                w.path("uk").asText("").trim(), w.path("us").asText("").trim(),
                senses, w.path("count").asInt(0));
    }

    /** 查词优先命中预生成词汇：词头/原形/常见屈折变形均尝试；未命中返回 null */
    public DictVO lookupCached(long taskId, String word) {
        if (word == null || word.isBlank()) {
            return null;
        }
        Map<String, VocabEntry> idx = index(taskId);
        if (idx == null || idx.isEmpty()) {
            return null;
        }
        String q = normalize(word);
        VocabEntry hit = idx.get(q);
        if (hit == null && JaText.containsJapanese(word)) {
            // #38 日语：点击的是活用形（食べました）→ Kuromoji 还原词典形再查
            hit = idx.get(normalize(JaText.baseOf(word)));
        }
        if (hit == null && !JaText.containsJapanese(word)) {
            for (String cand : inflections(q)) {
                hit = idx.get(cand);
                if (hit != null) {
                    break;
                }
            }
        }
        if (hit == null) {
            return null;
        }
        return new DictVO("vocab", word, hit.lemma().equalsIgnoreCase(word) ? "" : hit.lemma(),
                hit.uk(), hit.us(), hit.senses(), List.of(), null, List.of(), null);
    }

    private Map<String, VocabEntry> index(long taskId) {
        String path = taskService.artifactPathOf(taskId, TaskArtifact.VOCAB);
        if (path == null) {
            cache.remove(taskId);
            return Map.of();
        }
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(Path.of(path)).toMillis();
        } catch (Exception e) {
            cache.remove(taskId);
            return Map.of();
        }
        CacheEntry e = cache.get(taskId);
        if (e == null || !path.equals(e.path()) || e.mtime() != mtime) {
            Map<String, VocabEntry> idx = new ConcurrentHashMap<>();
            for (VocabEntry entry : fileOf(taskId).words()) {
                idx.put(normalize(entry.word()), entry);
                if (entry.lemma() != null && !entry.lemma().isEmpty()) {
                    idx.putIfAbsent(normalize(entry.lemma()), entry);
                }
            }
            e = new CacheEntry(path, mtime, idx);
            if (cache.size() > 500) {
                cache.clear(); // 按任务无逐出的缓存护栏（mtime 失效语义下清空安全）
            }
            cache.put(taskId, e);
        }
        return e.idx();
    }

    /** 查询词的候选还原形态（不含原词） */
    private static List<String> inflections(String w) {
        List<String> out = new ArrayList<>();
        if (w.endsWith("'s") || w.endsWith("’s")) {
            out.add(w.substring(0, w.length() - 2));
        }
        if (w.endsWith("ies") && w.length() > 4) {
            out.add(w.substring(0, w.length() - 3) + "y");
        }
        if (w.endsWith("es") && w.length() > 3) {
            out.add(w.substring(0, w.length() - 2));
        }
        if (w.endsWith("s") && !w.endsWith("ss") && w.length() > 2) {
            out.add(w.substring(0, w.length() - 1));
        }
        if (w.endsWith("ing") && w.length() > 5) {
            out.add(w.substring(0, w.length() - 3));
            out.add(w.substring(0, w.length() - 3) + "e");
        }
        if (w.endsWith("ed") && w.length() > 4) {
            out.add(w.substring(0, w.length() - 2));
            out.add(w.substring(0, w.length() - 1));
        }
        return out;
    }

    private static String normalize(String w) {
        if (w == null) {
            return "";
        }
        // 日语/中文词：保留汉字与假名（英文归一规则会把它们清成空串）
        if (JaText.containsJapanese(w)) {
            return JaText.normalize(w);
        }
        return w.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9'’-]", "");
    }
}
