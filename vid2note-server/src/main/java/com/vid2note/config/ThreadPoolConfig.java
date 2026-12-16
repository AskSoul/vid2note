package com.vid2note.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 流水线执行线程池：起步用 DB 任务表 + 线程池，接口预留替换 MQ。
 * 转写步骤的串行化由 ASR Sidecar（并发=1）保证，此处线程数控制下载/总结等 IO 并发。
 * 线程数 = 全服务器同时处理任务的上限，走 application.yml pipeline.pipeline-threads（云端 ASR 模式本机很轻，可调大）。
 */
@Configuration
public class ThreadPoolConfig {

    private final AppProperties props;

    public ThreadPoolConfig(AppProperties props) {
        this.props = props;
    }

    @Bean("pipelinePool")
    public ThreadPoolTaskExecutor pipelinePool() {
        int threads = Math.max(1, props.getPipeline().getPipelineThreads());
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setThreadNamePrefix("pipe-");
        // core=max：队列容量大（200），JDK 线程池只有队列打满才扩线程，max>core 形同虚设，直接取同值诚实表达并发上限
        ex.setCorePoolSize(threads);
        ex.setMaxPoolSize(threads);
        ex.setQueueCapacity(200);
        ex.initialize();
        return ex;
    }

    @Bean("cleanupPool")
    public ThreadPoolTaskExecutor cleanupPool() {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setThreadNamePrefix("cleanup-");
        ex.setCorePoolSize(1);
        ex.setMaxPoolSize(1);
        ex.setQueueCapacity(100);
        ex.initialize();
        return ex;
    }
}
