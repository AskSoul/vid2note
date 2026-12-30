package com.vid2note.portable;

import com.vid2note.config.PortableCapabilities;
import com.vid2note.task.LocalMediaService;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.core.env.Environment;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 便携版本地媒体库：直接使用 Windows 原生路径（不再映射容器 /mnt/d） */
class LocalMediaPortableTest {

    @Test
    @EnabledOnOs(OS.WINDOWS) // 便携版仅面向 Windows：路径校验要求盘符（Linux CI 跳过）
    void 便携版本地媒体库直接浏览本机Windows目录() throws Exception {
        Path root = Files.createTempDirectory("v2n-local-media-");
        Path sub = Files.createDirectory(root.resolve("sub"));
        Path media = root.resolve("demo.mp4");
        Files.write(media, new byte[]{1, 2, 3});

        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"portable"});
        when(env.getProperty("vid2note.file.root", "./data/files"))
                .thenReturn(root.resolve("data").resolve("files").toString());
        PortableCapabilities caps = new PortableCapabilities(env);

        UserSetting s = new UserSetting();
        s.setUserId(1L);
        s.setLocalMediaRoots(root.toString());
        UserSettingMapper mapper = mock(UserSettingMapper.class);
        when(mapper.selectById(1L)).thenReturn(s);
        SettingsService settings = new SettingsService(mapper, null, null, null, null, null, null);
        LocalMediaService svc = new LocalMediaService(settings, null, null, caps);

        LocalMediaService.MediaListVO list = svc.list(1L, root.toString());
        assertEquals(1, list.files().size());
        assertEquals("demo.mp4", list.files().get(0).name());
        assertTrue(list.files().get(0).path().endsWith("demo.mp4"));
        assertTrue(list.dirs().stream().anyMatch(d -> d.name().equals("sub") && d.path().endsWith("sub")));

        LocalMediaService.FolderScanVO scan = svc.scanFolder(1L, root.toString());
        assertEquals(1, scan.total());
        assertEquals(sub.getFileName().toString(), "sub");
    }
}
