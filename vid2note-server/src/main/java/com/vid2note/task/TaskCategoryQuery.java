package com.vid2note.task;

/** 分类计数查询参数（原 categoryCounts 的 6 个筛选参数 + taskOrigin 工作台 manual-only 过滤）。 */
public record TaskCategoryQuery(String status, Boolean archived, String platforms, String authorId,
                                boolean excludeSubscribedCreators, boolean excludeCollectionTasks,
                                String taskOrigin) {
    /** 旧调用兼容（不限定任务来源） */
    public TaskCategoryQuery(String status, Boolean archived, String platforms, String authorId,
                             boolean excludeSubscribedCreators, boolean excludeCollectionTasks) {
        this(status, archived, platforms, authorId, excludeSubscribedCreators, excludeCollectionTasks, null);
    }
}
