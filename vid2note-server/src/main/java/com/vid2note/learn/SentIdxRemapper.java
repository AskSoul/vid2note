package com.vid2note.learn;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.asr.Cue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 句子收藏/笔记按下标（sentIdx）持久化，而字幕行集会因「编辑字幕保存」或「重新生成文稿」变化——
 * 不重映射会把收藏/笔记整体错位到无关句子（重生成后句子边界重排、编辑删行后整体平移）。
 * 本组件在 cues 整表替换时按句开始时间做单调匹配（merge 匹配，O(n+m)）：
 * 能对上的行更新到新下标，对不上的（句子已消失）删除。
 */
@Component
public class SentIdxRemapper {

    private static final Logger log = LoggerFactory.getLogger(SentIdxRemapper.class);

    /** 两个开始时间差在此容差内视为同一句（重新转写后句界有 ±零点几秒漂移） */
    private static final double TOLERANCE_SEC = 0.4;

    private final LearnSentFavMapper favMapper;
    private final LearnSentNoteMapper noteMapper;

    public SentIdxRemapper(LearnSentFavMapper favMapper, LearnSentNoteMapper noteMapper) {
        this.favMapper = favMapper;
        this.noteMapper = noteMapper;
    }

    /**
     * @param oldCues 替换前的整表 cues（可空=首次生成，无需映射）
     * @param newCues 新整表 cues
     */
    public void remap(long userId, long taskId, List<Cue> oldCues, List<Cue> newCues) {
        if (oldCues == null || oldCues.isEmpty() || newCues == null || newCues.isEmpty()) {
            return;
        }
        if (oldCues.size() == newCues.size()) {
            boolean same = true;
            for (int i = 0; i < oldCues.size(); i++) {
                if (Double.compare(oldCues.get(i).s(), newCues.get(i).s()) != 0) {
                    same = false;
                    break;
                }
            }
            if (same) {
                return; // 行集未变化（只改了文本），下标天然对齐
            }
        }
        Map<Integer, Integer> mapping = monotoneMatch(oldCues, newCues);
        if (mapping.isEmpty()) {
            return;
        }
        int moved = remapFavs(userId, taskId, mapping) + remapNotes(userId, taskId, mapping);
        if (moved > 0) {
            log.info("句子收藏/笔记已按新字幕重映射下标: taskId={}, moved={}", taskId, moved);
        }
    }

    /** 双指针单调匹配：两边都按 s 升序，|s差|≤容差视为同一句；返回 旧下标→新下标 */
    static Map<Integer, Integer> monotoneMatch(List<Cue> oldCues, List<Cue> newCues) {
        Map<Integer, Integer> mapping = new HashMap<>();
        int j = 0;
        for (int i = 0; i < oldCues.size() && j < newCues.size(); ) {
            double diff = newCues.get(j).s() - oldCues.get(i).s();
            if (Math.abs(diff) <= TOLERANCE_SEC) {
                mapping.put(i, j);
                i++;
                j++;
            } else if (diff < 0) {
                j++; // 新表这句在旧表没有对应（新增/前句被拆）
            } else {
                i++; // 旧表这句在新表没有对应（被删）
            }
        }
        return mapping;
    }

    private int remapFavs(long userId, long taskId, Map<Integer, Integer> mapping) {
        List<LearnSentFav> rows = favMapper.selectList(new LambdaQueryWrapper<LearnSentFav>()
                .eq(LearnSentFav::getUserId, userId).eq(LearnSentFav::getTaskId, taskId));
        return applyMapping(rows, mapping, row -> {
            LearnSentFav r = (LearnSentFav) row;
            r.setSentIdx(mapping.get(r.getSentIdx()));
            favMapper.updateById(r);
        }, row -> {
            int idx = ((LearnSentFav) row).getSentIdx();
            favMapper.deleteById(((LearnSentFav) row).getId());
            return idx;
        });
    }

    private int remapNotes(long userId, long taskId, Map<Integer, Integer> mapping) {
        List<LearnSentNote> rows = noteMapper.selectList(new LambdaQueryWrapper<LearnSentNote>()
                .eq(LearnSentNote::getUserId, userId).eq(LearnSentNote::getTaskId, taskId));
        return applyMapping(rows, mapping, row -> {
            LearnSentNote r = (LearnSentNote) row;
            r.setSentIdx(mapping.get(r.getSentIdx()));
            noteMapper.updateById(r);
        }, row -> {
            int idx = ((LearnSentNote) row).getSentIdx();
            noteMapper.deleteById(((LearnSentNote) row).getId());
            return idx;
        });
    }

    private interface UpdateOp {
        void run(Object row);
    }

    private interface DeleteOp {
        int run(Object row);
    }

    private int applyMapping(List<?> rows, Map<Integer, Integer> mapping, UpdateOp update, DeleteOp delete) {
        int moved = 0;
        for (Object row : new ArrayList<>(rows)) {
            Integer oldIdx = null;
            Integer newIdx = null;
            if (row instanceof LearnSentFav f) {
                oldIdx = f.getSentIdx();
                newIdx = mapping.get(oldIdx);
            } else if (row instanceof LearnSentNote n) {
                oldIdx = n.getSentIdx();
                newIdx = mapping.get(oldIdx);
            }
            if (oldIdx == null) {
                continue;
            }
            if (newIdx == null) {
                delete.run(row); // 原句已不存在（被删行/分句重排对不上）
            } else if (newIdx.intValue() != oldIdx.intValue()) {
                update.run(row);
                moved++;
            }
        }
        return moved;
    }
}
