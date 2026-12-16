package com.vid2note.task;

import java.util.List;

/**
 * 任务状态机（技术文档 §4）：
 * PENDING → DOWNLOADING → TRANSCRIBING → SUMMARIZING → MINDMAPPING → DONE
 * 任一步骤失败 → FAILED（retry 从失败步骤继续）
 */
public final class TaskStatus {

    private TaskStatus() {
    }

    public static final String PENDING = "PENDING";
    public static final String DOWNLOADING = "DOWNLOADING";
    public static final String TRANSCRIBING = "TRANSCRIBING";
    public static final String SUMMARIZING = "SUMMARIZING";
    public static final String MINDMAPPING = "MINDMAPPING";
    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";
    public static final String DELETED = "DELETED";

    public static final List<String> PROCESSING =
            List.of(PENDING, DOWNLOADING, TRANSCRIBING, SUMMARIZING, MINDMAPPING);

    public static boolean isProcessing(String status) {
        return PROCESSING.contains(status);
    }
}
