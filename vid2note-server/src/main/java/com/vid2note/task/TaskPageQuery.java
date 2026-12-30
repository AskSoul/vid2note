package com.vid2note.task;

/** 列表查询参数（聚合 page 的原 8 个参数，避免长参数列表；taskOrigin 2026-12-26 工作台 manual-only 过滤）。 */
public record TaskPageQuery(String status, int page, int size, Boolean archived, Long categoryId,
                            String authorId, boolean excludeSubscribedCreators, boolean excludeCollectionTasks,
                            String taskOrigin) {
    /** 旧调用兼容（不限定任务来源） */
    public TaskPageQuery(String status, int page, int size, Boolean archived, Long categoryId,
                         String authorId, boolean excludeSubscribedCreators, boolean excludeCollectionTasks) {
        this(status, page, size, archived, categoryId, authorId, excludeSubscribedCreators,
                excludeCollectionTasks, null);
    }
}
