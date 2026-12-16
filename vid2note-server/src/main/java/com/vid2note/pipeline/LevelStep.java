package com.vid2note.pipeline;

import com.vid2note.task.LevelService;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 步骤4.9：素材难度分级（docs/07，需求池 #2）——VocabStep/ChunkStep 之后本地离线判定 CEFR 等级，
 * 不调 LLM、不产文件，结果写 video_task.lang/lang_level/level_metrics 三列。
 * 覆盖时机：新任务/重试/文稿重新生成（regen 的 doom 链删 CUES 重跑管线，本步随之重算并清旧值）/vocab regen 自动刷新。
 * 定级失败不影响任务完成（等级留空，任务照常 DONE）。
 */
@Component
@Order(47)
public class LevelStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(LevelStep.class);

    private final LevelService levelService;

    public LevelStep(LevelService levelService) {
        this.levelService = levelService;
    }

    @Override
    public String name() {
        return "level";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 仅 cues 产物缺失时跳过（与重试续跑口径一致）：computeForTask 幂等，重跑只是重复本地毫秒级计算
        return !ctx.ops().hasArtifact(TaskArtifact.CUES);
    }

    @Override
    public void run(TaskContext ctx) {
        ctx.checkCancelled();
        ctx.ops().status(TaskStatus.SUMMARIZING, 97, "评估英语难度…");
        try {
            // 首次运行会触发词频数据一次性回填（分钟级，allowBackfill=true）
            levelService.computeForTask(ctx.taskId(), true);
        } catch (Exception e) {
            // 定级是选材辅助信息：失败不升级为任务失败（docs/07 §3 B3）
            log.warn("难度定级失败（不影响任务完成）: taskId={} -> {}", ctx.taskId(), e.getMessage());
        }
    }
}
