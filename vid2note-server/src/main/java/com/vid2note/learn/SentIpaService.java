package com.vid2note.learn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.asr.Cue;
import com.vid2note.common.util.AtomicFiles;
import com.vid2note.common.util.StripedLocks;
import com.vid2note.learn.dto.DictVO;
import com.vid2note.pipeline.TranscribeStep;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 整句 IPA（P1 商品力）：按句拼接词级音标，显示在字幕句卡下方。
 * 数据源=vocab.json 预生成词汇（词头+lemma 索引）优先，缺词批量查内置 ECDICT 全局库（单连接秒级）；
 * 仍缺音标的词直接省略不硬拼（红线：质量好于竞品糙版，如 laɪk 拼成 laik）。
 * 产物 ipa.json 结构 {ipa:[{s: cue开始秒, text: "/音标/ /音标/ ..."}]}，按 cue.s 与字幕行对齐
 * （normalize/编辑漂移免疫，同 cues-i18n 思路）；mtime 缓存照抄 VocabService，文稿 regen 随 doomed 失效重出。
 */
@Service
public class SentIpaService {

    private static final Logger log = LoggerFactory.getLogger(SentIpaService.class);

    /** 英文词切分（含撇号/连字符），与前端 utils/words.ts splitWords 同规则 */
    private static final Pattern WORD_RE = Pattern.compile("[A-Za-z][A-Za-z'’\\-]*");

    /** 一句的 IPA 行：s=句开始秒（与 cue.s 对齐），text=逐词音标（斜杠包裹、空格分隔） */
    public record IpaLine(double s, String text) {
    }

    public record IpaVO(List<IpaLine> ipa) {
    }

    private record CacheEntry(String path, long mtime, List<IpaLine> lines) {
    }

    private final TaskService taskService;
    private final VocabService vocabService;
    private final DictLibraryService dictLibraryService;
    private final ObjectMapper om;
    private final ConcurrentHashMap<Long, CacheEntry> cache = new ConcurrentHashMap<>();
    /** 生成互斥（同任务并发首请求只生成一次；固定条带锁不随任务数增长） */
    private final StripedLocks genLocks = new StripedLocks(64);

    public SentIpaService(TaskService taskService, VocabService vocabService,
                          DictLibraryService dictLibraryService, ObjectMapper om) {
        this.taskService = taskService;
        this.vocabService = vocabService;
        this.dictLibraryService = dictLibraryService;
        this.om = om;
    }

    /** 整句 IPA（无产物则同步生成并缓存；无文稿/全无英文词/生成失败返回 null，前端按未生成处理） */
    public IpaVO ipaOf(long taskId) {
        List<IpaLine> lines = linesOf(taskId);
        if (lines.isEmpty()) {
            synchronized (genLocks.of(taskId)) {
                lines = linesOf(taskId); // 双检：等锁期间另一线程可能已生成
                if (lines.isEmpty()) {
                    lines = generate(taskId);
                }
            }
            if (lines.isEmpty()) {
                return null;
            }
        }
        return new IpaVO(lines);
    }

    /** mtime 缓存读取（照抄 VocabService 模式） */
    private List<IpaLine> linesOf(long taskId) {
        String path = taskService.artifactPathOf(taskId, TaskArtifact.IPA);
        if (path == null) {
            cache.remove(taskId);
            return List.of();
        }
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(Path.of(path)).toMillis();
        } catch (Exception e) {
            cache.remove(taskId);
            return List.of();
        }
        CacheEntry e = cache.get(taskId);
        if (e == null || !path.equals(e.path()) || e.mtime() != mtime) {
            try {
                IpaVO vo = om.readValue(Path.of(path).toFile(), IpaVO.class);
                e = new CacheEntry(path, mtime, vo == null || vo.ipa() == null ? List.of() : vo.ipa());
            } catch (Exception ex) {
                log.warn("ipa.json 读取失败: taskId={}", taskId, ex);
                e = new CacheEntry(path, mtime, List.of());
            }
            if (cache.size() > 500) {
                cache.clear(); // 按任务无逐出的缓存护栏（mtime 失效语义下清空安全）
            }
            cache.put(taskId, e);
        }
        return e.lines();
    }

    /** 生成整句 IPA 并写产物登记（文稿 regen 删除产物后下次请求重出） */
    private List<IpaLine> generate(long taskId) {
        String cuesPath = taskService.artifactPathOf(taskId, TaskArtifact.CUES);
        if (cuesPath == null) {
            return List.of();
        }
        try {
            // 与 note 响应同口径 normalize（句卡显示的行）
            List<Cue> cues = om.readValue(Path.of(cuesPath).toFile(), new TypeReference<List<Cue>>() {
            });
            cues = TranscribeStep.normalize(cues);
            // 逐句切词 + 全量去重
            List<List<String>> perCue = new ArrayList<>(cues.size());
            Set<String> words = new LinkedHashSet<>();
            for (Cue c : cues) {
                List<String> ws = new ArrayList<>();
                Matcher m = WORD_RE.matcher(c.t() == null ? "" : c.t());
                while (m.find()) {
                    ws.add(m.group());
                }
                perCue.add(ws);
                words.addAll(ws);
            }
            if (words.isEmpty()) {
                return List.of(); // 非英文内容不生成
            }
            // 音标索引：vocab 优先（预生成产物零成本），缺词批量查内置 ECDICT
            Map<String, String[]> phons = new HashMap<>();
            List<String> miss = new ArrayList<>();
            for (String w : words) {
                DictVO vo = vocabService.lookupCached(taskId, w);
                String ipa = pick(vo == null ? null : new String[]{vo.uk(), vo.us()});
                if (ipa != null) {
                    phons.put(w.toLowerCase(Locale.ROOT), new String[]{ipa});
                } else {
                    miss.add(w);
                }
            }
            if (!miss.isEmpty()) {
                Map<String, DictVO> builtin = dictLibraryService.lookupBuiltinBatch(miss);
                for (String w : miss) {
                    DictVO vo = builtin.get(w.toLowerCase(Locale.ROOT));
                    String ipa = vo == null ? null : pick(new String[]{vo.uk(), vo.us()});
                    if (ipa != null) {
                        phons.put(w.toLowerCase(Locale.ROOT), new String[]{ipa});
                    }
                }
            }
            // 逐句拼（缺词省略该词音标，不硬拼）
            List<IpaLine> out = new ArrayList<>();
            for (int i = 0; i < cues.size(); i++) {
                List<String> ws = perCue.get(i);
                if (ws.isEmpty()) {
                    continue;
                }
                StringBuilder sb = new StringBuilder();
                for (String w : ws) {
                    String[] p = phons.get(w.toLowerCase(Locale.ROOT));
                    if (p == null) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append('/').append(p[0]).append('/');
                }
                if (sb.length() == 0) {
                    continue;
                }
                out.add(new IpaLine(cues.get(i).s(), sb.toString()));
            }
            if (out.isEmpty()) {
                return List.of();
            }
            // 写产物 + 登记（任务目录=CUES 父目录，与 cues-i18n 同推法）
            Path dir = Path.of(cuesPath).getParent();
            Path target = dir.resolve("ipa.json");
            AtomicFiles.writeString(target, om.writeValueAsString(new IpaVO(out)));
            taskService.addArtifact(taskId, TaskArtifact.IPA, target.toString());
            log.info("整句 IPA 已生成: taskId={}, lines={}", taskId, out.size());
            cache.put(taskId, new CacheEntry(target.toString(), Files.getLastModifiedTime(target).toMillis(), out));
            return out;
        } catch (Exception e) {
            log.warn("整句 IPA 生成失败: taskId={}", taskId, e);
            return List.of();
        }
    }

    /** 音标取值：美音优先（与查词自动发音默认一致），缺美音用英音，都缺返回 null（省略） */
    private static String pick(String[] ukUs) {
        if (ukUs == null) {
            return null;
        }
        if (ukUs[1] != null && !ukUs[1].isBlank()) {
            return ukUs[1].trim();
        }
        if (ukUs[0] != null && !ukUs[0].isBlank()) {
            return ukUs[0].trim();
        }
        return null;
    }
}
