package com.vid2note.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

/**
 * 纯单元测试用 MyBatis-Plus Lambda 缓存初始化（2026-12-25 M3.3）：
 * LambdaUpdateWrapper/LambdaQueryWrapper 的 set/eq 需要实体 TableInfo 缓存；测试不启动 Spring/MyBatis，
 * 这里手动注册本包相关实体的 TableInfo（幂等）。
 */
final class MybatisTestSupport {

    private static boolean initialized;

    private MybatisTestSupport() {
    }

    static synchronized void init() {
        if (initialized) {
            return;
        }
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, VideoTask.class);
        TableInfoHelper.initTableInfo(assistant, TaskCategory.class);
        TableInfoHelper.initTableInfo(assistant, TaskGroup.class);
        TableInfoHelper.initTableInfo(assistant, TaskArtifact.class);
        initialized = true;
    }
}
