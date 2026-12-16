package com.vid2note.learn;

import com.vid2note.task.PlatformContentPublishedEvent;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 平台素材上架 → 双语译文预生成（2026-11-16，用户产品口径：上架内容的双语在服务端做好，
 * 买家播放只读缓存，不再消耗 AI 额度；买家侧 AI 只留 AI 讲解与 AI 查词）。
 *
 * 串行单线程队列：批量上架 50 期时逐个任务翻译，避免 50×4 并发打爆 LLM 速率/额度；
 * 失败仅记日志（译文缺失时买家侧仍可回退原文，不影响观看），可在管理后台「补齐双语」重试。
 */
@Component
public class PlatformI18nListener {

    private static final Logger log = LoggerFactory.getLogger(PlatformI18nListener.class);

    private final SubtitleI18nService i18nService;
    private final VideoTaskMapper taskMapper;
    private final AtomicInteger seq = new AtomicInteger();
    /** 串行队列：上架后逐个任务预翻译（顺序执行=额度与速率可控） */
    private final ExecutorService queue = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "platform-i18n-" + seq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    public PlatformI18nListener(SubtitleI18nService i18nService, VideoTaskMapper taskMapper) {
        this.i18nService = i18nService;
        this.taskMapper = taskMapper;
    }

    @EventListener
    public void onPublished(PlatformContentPublishedEvent e) {
        queue.submit(() -> {
            VideoTask t = taskMapper.selectById(e.taskId());
            if (t == null) {
                return;
            }
            try {
                i18nService.prepareForPlatformTask(t);
            } catch (Exception ex) {
                log.warn("平台素材双语预生成失败（可在管理后台补齐）: taskId={}, {}", e.taskId(), ex.getMessage());
            }
        });
    }
}
