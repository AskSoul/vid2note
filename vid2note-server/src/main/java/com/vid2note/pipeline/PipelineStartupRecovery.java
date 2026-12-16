package com.vid2note.pipeline;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 启动恢复：流水线线程不跨进程存活，上一进程遗留的"处理中"任务永远卡住，
 * 启动时统一标记为失败（错误信息引导重试，已完成步骤的产物会自动跳过）。
 * 满足非功能需求"处理流程任一步骤失败不丢用户数据，可从失败步骤重试"。
 */
@Component
public class PipelineStartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PipelineStartupRecovery.class);

    private final VideoTaskMapper taskMapper;

    public PipelineStartupRecovery(VideoTaskMapper taskMapper) {
        this.taskMapper = taskMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        int recovered = taskMapper.update(null, new LambdaUpdateWrapper<VideoTask>()
                .in(VideoTask::getStatus, TaskStatus.PROCESSING)
                .set(VideoTask::getStatus, TaskStatus.FAILED)
                .set(VideoTask::getErrorCode, "SERVER_RESTART")
                .set(VideoTask::getErrorMsg, "服务重启导致任务中断，请重试（已完成的下载/转写步骤会自动跳过）")
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        if (recovered > 0) {
            log.warn("已恢复 {} 个服务重启遗留的处理中任务（标记为可重试）", recovered);
        }
    }
}
