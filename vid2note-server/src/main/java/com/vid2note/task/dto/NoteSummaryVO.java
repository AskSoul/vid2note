package com.vid2note.task.dto;

/**
 * 首页「笔记」聚合行：以视频为单位统计字幕笔记数 + 句收藏数（仅有收藏无笔记的视频也进笔记页）。
 * groupId/categoryId/boardOrder/createdAt 供笔记页复用工作台同套管理（分类筛选/分组导航/自定义排序/拖拽落位换算）。
 */
public record NoteSummaryVO(long taskId, String title, String coverUrl, long noteCount, long favCount,
                            /** 工作台分组归属（历史字段，笔记页 2026-12-06 起改用下面的 notes*） */
                            Long groupId, Long categoryId, Integer boardOrder,
                            /** 笔记页分组归属与顺序（2026-12-06 分组隔离）：与工作台 groupId/boardOrder 独立 */
                            Long notesGroupId, Integer notesBoardOrder,
                            String createdAt, String lastNoteAt,
                            /** 素材期号（2026-11-16 买家侧「按期号排序」用；null=未编期号） */
                            String issueNo,
                            /** 是否有非空随手笔记（2026-12-15：随记也把任务带进笔记页） */
                            boolean hasQuickNote) {
}
