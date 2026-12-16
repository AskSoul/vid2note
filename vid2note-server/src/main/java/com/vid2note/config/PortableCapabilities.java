package com.vid2note.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 运行形态查询：是否为 Windows 便携版（portable profile），以及本地 ASR 扩展包是否已安装。
 * 供 ProviderService 在便携版未安装扩展时不自动创建「内置 FunASR」兜底卡，
 * 避免首次引导/设置页误以为本地语音识别已可用。
 */
@Component
public class PortableCapabilities {

    private final boolean portable;
    private final Path dataDir;

    public PortableCapabilities(Environment env) {
        this.portable = Arrays.asList(env.getActiveProfiles()).contains("portable");
        String fileRoot = env.getProperty("vid2note.file.root", "./data/files");
        Path root = Path.of(fileRoot).toAbsolutePath().normalize();
        this.dataDir = root.getParent() != null ? root.getParent() : root;
    }

    public boolean isPortable() {
        return portable;
    }

    public Path dataDir() {
        return dataDir;
    }

    public Path asrDir() {
        return dataDir.resolve("asr");
    }

    /** Docker/MySQL 版内置 FunASR 始终可用；便携版必须有已安装标记（installed.json） */
    public boolean isLocalAsrInstalled() {
        if (!portable) {
            return true;
        }
        return Files.isRegularFile(asrDir().resolve("installed.json"));
    }
}
