package com.vid2note.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 便携版（portable profile）数据目录预创建：SQLite 连接串指向 ${VID2NOTE_DATA_DIR}/vid2note.db，
 * 但 sqlite-jdbc 不会自动创建父目录；数据源初始化前先建好 data/、data/files/ 等目录。
 * 通过 META-INF/spring.factories 注册，在 Spring 容器启动（DataSource 创建）之前执行。
 */
public class PortableDataDirInitializer implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        String profiles = env.getProperty("spring.profiles.active", "");
        if (!profiles.contains("portable") && !env.acceptsProfiles(Profiles.of("portable"))) {
            return;
        }
        String raw = env.getProperty("VID2NOTE_DATA_DIR");
        if (raw == null || raw.isBlank()) {
            raw = env.getProperty("vid2note.data-dir", "data");
        }
        try {
            Path dataDir = Path.of(raw).toAbsolutePath().normalize();
            Files.createDirectories(dataDir);
            Files.createDirectories(dataDir.resolve("files"));
            Files.createDirectories(dataDir.resolve("logs"));
            Files.createDirectories(dataDir.resolve("config"));
        } catch (IOException e) {
            throw new IllegalStateException("无法创建便携版数据目录: " + raw, e);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
