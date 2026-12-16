package com.vid2note.pipeline;

/**
 * 流水线步骤接口：实现为 Spring Bean，执行器按 @Order 顺序执行。
 */
public interface PipelineStep {

    String name();

    /** 是否跳过该步骤（产物已存在 / 上传任务跳过下载 / 用户关闭总结等） */
    boolean skip(TaskContext ctx);

    void run(TaskContext ctx) throws Exception;
}
