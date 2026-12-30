package com.vid2note.common.util;

import com.vid2note.config.PortableCapabilities;
import com.vid2note.task.LocalMediaService;
import com.vid2note.task.TaskGroupService;
import com.vid2note.task.TaskService;
import com.vid2note.user.SettingsService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 外部调用/外部输入边界单测：URL 协议白名单、DRM 拦截、本地媒体路径穿越防护。 */
class ExternalBoundaryTest {

    @Test
    void extractUrlOnlyAcceptsHttpAndHttps() {
        assertNull(Platforms.extractUrl("file:///C:/Windows/win.ini"));
        assertNull(Platforms.extractUrl("javascript:alert(1)"));
        assertNull(Platforms.extractUrl("ftp://example.com/video.mp4"));
        assertEquals("https://www.bilibili.com/video/BV1x",
                Platforms.extractUrl("看这个 https://www.bilibili.com/video/BV1x ！"));
    }

    @Test
    void drmHostCheckIsCaseInsensitiveAndHostBoundedEnough() {
        assertEquals(true, Platforms.isDrmBlocked("HTTPS://WWW.IQIYI.COM/v_abc.html"));
        assertEquals(false, Platforms.isDrmBlocked("https://notiqiyi.com/v_abc.html".replace("notiqiyi", "example")));
    }

    @Test
    void localMediaPathMappingRejectsTraversalAndUnknownDrive() {
        PortableCapabilities caps = Mockito.mock(PortableCapabilities.class);
        Mockito.when(caps.isPortable()).thenReturn(false);
        LocalMediaService svc = new LocalMediaService(Mockito.mock(SettingsService.class),
                Mockito.mock(TaskService.class), Mockito.mock(TaskGroupService.class), caps);
        assertNull(ReflectionTestUtils.invokeMethod(svc, "toContainer", "D:\\Videos\\..\\secret.txt"));
        assertNull(ReflectionTestUtils.invokeMethod(svc, "toContainer", "C:\\Videos\\a.mp4"));
        assertNull(ReflectionTestUtils.invokeMethod(svc, "toContainer", "/etc/passwd"));
        assertNull(ReflectionTestUtils.invokeMethod(svc, "toContainer", "D:/Videos/../../secret.mp4"));
        assertEquals("/mnt/d/Videos/a.mp4",
                ReflectionTestUtils.invokeMethod(svc, "toContainer", "D:\\Videos\\a.mp4").toString().replace('\\', '/'));
    }
}
