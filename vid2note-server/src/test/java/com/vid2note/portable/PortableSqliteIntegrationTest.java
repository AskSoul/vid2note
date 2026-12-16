package com.vid2note.portable;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sun.net.httpserver.HttpServer;
import com.vid2note.asr.PortableAsrExtensionProperties;
import com.vid2note.asr.PortableAsrExtensionService;
import com.vid2note.auth.LoginUser;
import com.vid2note.config.SchemaMigration;
import com.vid2note.follow.CreatorSubscription;
import com.vid2note.follow.CreatorSubscriptionMapper;
import com.vid2note.follow.SubscriptionVideo;
import com.vid2note.follow.SubscriptionVideoMapper;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.user.ProviderService;
import com.vid2note.user.UserUiPref;
import com.vid2note.user.UserUiPrefMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 便携版（portable profile + SQLite）核心持久化回归：
 * 25 表建表、WAL、无 MySQL 迁移器、时间参数化的订阅查询、insertIgnore/upsert 双库实现、
 * SQLite 分页方言与 LocalDateTime/byte[] 读写。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("portable")
class PortableSqliteIntegrationTest {

    private static final Path DATA_DIR;

    static {
        try {
            DATA_DIR = Files.createTempDirectory("v2n-portable-it-");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
        System.setProperty("VID2NOTE_DATA_DIR", DATA_DIR.toString());
        System.setProperty("VID2NOTE_MASTER_KEY", "portable-it-master-key-0123456789");
        System.setProperty("VID2NOTE_JWT_SECRET", "portable-it-jwt-secret-0123456789abcdef");
        System.setProperty("VID2NOTE_INTERNAL_TOKEN", "portable-it-internal-token-0123456789");
    }

    @Autowired
    DataSource dataSource;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ApplicationContext context;
    @Autowired
    CreatorSubscriptionMapper subMapper;
    @Autowired
    SubscriptionVideoMapper videoMapper;
    @Autowired
    UserUiPrefMapper prefMapper;
    @Autowired
    VideoTaskMapper taskMapper;
    @Autowired
    PortableAsrExtensionService asrExt;
    @Autowired
    PortableAsrExtensionProperties asrExtProps;
    @Autowired
    ProviderService providerService;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM subscription_video");
        jdbc.update("DELETE FROM creator_subscription");
        jdbc.update("DELETE FROM user_ui_pref");
        jdbc.update("DELETE FROM video_task");
    }

    @Test
    void 建表25张且开启WAL并跳过MySQL迁移器() throws Exception {
        Integer tables = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", Integer.class);
        assertEquals(25, tables);
        try (Connection c = dataSource.getConnection()) {
            assertEquals("wal", c.createStatement().executeQuery("PRAGMA journal_mode").getString(1));
        }
        assertTrue(Files.isDirectory(DATA_DIR.resolve("files")));
        assertTrue(context.getBeansOfType(SchemaMigration.class).isEmpty(), "portable 不应注册 MySQL SchemaMigration");
        Integer users = jdbc.queryForObject("SELECT COUNT(*) FROM \"user\" WHERE id=1 AND account_id='local'", Integer.class);
        assertEquals(1, users);
    }

    @Test
    void 订阅待检查时间条件由Java传参生效() {
        LocalDateTime now = LocalDateTime.now();
        CreatorSubscription due = sub(1L, "due", now.minusHours(2), null, 1);
        CreatorSubscription fresh = sub(1L, "fresh", now.minusMinutes(1), null, 1);
        CreatorSubscription backedOff = sub(1L, "backoff", now.minusHours(2), now.plusMinutes(10), 1);
        CreatorSubscription disabled = sub(1L, "disabled", now.minusHours(2), null, 0);
        List<CreatorSubscription> got = subMapper.listDue(1L, 30, 20);
        assertEquals(List.of("due"), got.stream().map(CreatorSubscription::getCreatorUid).toList());
        assertNotNull(due.getId());
        assertNotNull(fresh.getId());
        assertNotNull(backedOff.getId());
        assertNotNull(disabled.getId());
    }

    @Test
    void 订阅视频忽略重复插入并按时间窗口过滤() {
        CreatorSubscription s = sub(1L, "yt", LocalDateTime.now(), null, 1);
        s.setPlatform("youtube");
        subMapper.updateById(s);

        assertEquals(1, videoMapper.insertIgnore(s.getId(), "v1", "https://v/1", "视频1",
                BigDecimal.valueOf(12.5), "cover", LocalDateTime.now(), SubscriptionVideo.STATE_NEW));
        assertEquals(0, videoMapper.insertIgnore(s.getId(), "v1", "https://v/2", "重复",
                null, null, null, SubscriptionVideo.STATE_NEW), "重复 videoId 应静默返回 0");

        LocalDateTime now = LocalDateTime.now();
        SubscriptionVideo old = new SubscriptionVideo();
        old.setSubscriptionId(s.getId());
        old.setVideoId("v-old");
        old.setTitle("旧");
        old.setState(SubscriptionVideo.STATE_SKIPPED);
        old.setTitleVerified(1);
        old.setCreatedAt(now.minusDays(40));
        old.setUpdatedAt(now.minusDays(40));
        videoMapper.insert(old);

        assertEquals(1, videoMapper.markState(videoMapper.selectOne(new LambdaQueryWrapper<SubscriptionVideo>()
                .eq(SubscriptionVideo::getVideoId, "v1")).getId(), SubscriptionVideo.STATE_SKIPPED));
        List<SubscriptionVideo> inboxSkipped = videoMapper.listForInbox(1L, 50, 30, false);
        assertEquals(List.of("v1"), inboxSkipped.stream().map(SubscriptionVideo::getVideoId).toList(),
                "30 天内 skipped 仍显示，超 30 天的 skipped 不返回");
        assertEquals(1, videoMapper.countSkippedOlderThan(1L, 30));

        assertEquals(1, videoMapper.markQueued(videoMapper.selectOne(new LambdaQueryWrapper<SubscriptionVideo>()
                .eq(SubscriptionVideo::getVideoId, "v1")).getId(), 99L));
        assertTrue(videoMapper.listForInbox(1L, 50, 30, false).isEmpty(), "queued 默认不返回");
        List<SubscriptionVideo> inboxWithQueued = videoMapper.listForInbox(1L, 50, 30, true);
        assertEquals(List.of("v1"), inboxWithQueued.stream().map(SubscriptionVideo::getVideoId).toList());

        assertEquals(1, videoMapper.updateDetails(s.getId(), "v1", "新标题", "新封面",
                BigDecimal.valueOf(20), now));
        assertEquals(1, videoMapper.applyVerifiedTitle(s.getId(), "v1", "校验标题", null, null, null));
        SubscriptionVideo cur = videoMapper.selectOne(new LambdaQueryWrapper<SubscriptionVideo>()
                .eq(SubscriptionVideo::getVideoId, "v1"));
        assertEquals("校验标题", cur.getTitle());
        assertEquals(1, cur.getTitleVerified());
        assertNotNull(cur.getTitleTriedAt());
        assertEquals(1, videoMapper.markTitleTried(s.getId(), "v1"));

        assertEquals(1, videoMapper.insertIgnore(s.getId(), "v2", "https://v/2", "待校正",
                null, null, null, SubscriptionVideo.STATE_NEW));
        assertTrue(videoMapper.listPendingTitleFix(1L, 10, 60).stream()
                .anyMatch(v -> "v2".equals(v.getVideoId())), "未尝试过的应进入待校正列表");
        assertEquals(1, videoMapper.markTitleTried(s.getId(), "v2"));
        assertTrue(videoMapper.listPendingTitleFix(1L, 10, 60).stream()
                .noneMatch(v -> "v2".equals(v.getVideoId())), "刚尝试过的不应再进入待校正列表");
    }

    @Test
    void 界面偏好upsert先插后改且时间正常() {
        assertEquals(1, prefMapper.upsert(1L, "v2n-theme", "dark"));
        UserUiPref row = prefMapper.selectOne(new LambdaQueryWrapper<UserUiPref>()
                .eq(UserUiPref::getUserId, 1L).eq(UserUiPref::getPrefKey, "v2n-theme"));
        assertNotNull(row);
        assertEquals("dark", row.getPrefValue());
        assertNotNull(row.getUpdatedAt());

        assertEquals(1, prefMapper.upsert(1L, "v2n-theme", "light"));
        assertEquals(1, prefMapper.selectCount(new LambdaQueryWrapper<UserUiPref>()
                .eq(UserUiPref::getUserId, 1L).eq(UserUiPref::getPrefKey, "v2n-theme")));
        UserUiPref updated = prefMapper.selectOne(new LambdaQueryWrapper<UserUiPref>()
                .eq(UserUiPref::getUserId, 1L).eq(UserUiPref::getPrefKey, "v2n-theme"));
        assertEquals("light", updated.getPrefValue());
        assertFalse(updated.getUpdatedAt().isBefore(row.getUpdatedAt()));
    }

    @Test
    void SQLite分页方言与LocalDateTime读写() {
        for (int i = 0; i < 5; i++) {
            VideoTask t = new VideoTask();
            t.setUserId(1L);
            t.setTaskType(VideoTask.TYPE_UPLOAD);
            t.setTitle("分页测试" + i);
            t.setStatus("DONE");
            t.setCreatedAt(LocalDateTime.of(2026, 12, 16, 10, i, 0));
            t.setUpdatedAt(t.getCreatedAt());
            t.setDuration(BigDecimal.valueOf(10 + i * 0.5));
            t.setPublishedAt(LocalDateTime.of(2026, 12, 1, 8, 0, i));
            taskMapper.insert(t);
            assertNotNull(t.getId());
        }
        Page<VideoTask> page = taskMapper.selectPage(new Page<>(2, 2),
                new LambdaQueryWrapper<VideoTask>().orderByAsc(VideoTask::getId));
        assertEquals(5, page.getTotal());
        assertEquals(2, page.getRecords().size());
        VideoTask first = page.getRecords().get(0);
        assertEquals("分页测试2", first.getTitle());
        assertEquals(0, new BigDecimal("11.0").compareTo(first.getDuration()));
        assertEquals(2, first.getPublishedAt().getSecond());
    }

    @Test
    void 本地ASR扩展包本地上传安装与卸载() throws Exception {
        asrExt.uninstall();
        LoginUser user = new LoginUser(1L, "local@vid2note", "ADMIN");
        assertTrue(providerService.list(user, "asr", null).isEmpty(), "便携版未安装扩展时不应自动出现本地 FunASR 卡");

        byte[] zip = fakeExtensionZip("test-up-1");
        Path zipPath = Files.createTempFile("v2n-asr-ext-", ".zip");
        Files.write(zipPath, zip);
        PortableAsrExtensionService.StatusVO st = asrExt.startInstallFromUpload(zipPath, "ext.zip");
        assertTrue(st.state().equals("VERIFYING") || st.state().equals("EXTRACTING") || st.installed());
        st = waitAsrExtTerminal();
        assertTrue(st.installed(), "应安装成功: " + st.error());
        assertEquals("INSTALLED", st.state());
        assertEquals("test-up-1", st.version());
        assertTrue(st.localActive(), "安装后应自动启用本地 ASR 供应商");
        assertNotNull(st.localProviderId());
        assertTrue(Files.isRegularFile(DATA_DIR.resolve("asr").resolve("installed.json")));
        assertTrue(providerService.list(user, "asr", null).stream().anyMatch(p -> "local".equals(p.preset()) && p.enabled()));

        PortableAsrExtensionService.StatusVO after = asrExt.uninstall();
        assertFalse(after.installed());
        assertFalse(after.localActive());
        assertFalse(Files.exists(DATA_DIR.resolve("asr")));
        assertTrue(providerService.list(user, "asr", null).isEmpty(), "卸载后本地 ASR 卡应移除");
    }

    @Test
    void 本地ASR扩展包下载安装走SHA校验与进度() throws Exception {
        asrExt.uninstall();
        byte[] zip = fakeExtensionZip("test-dl-2");
        String sha = sha256Hex(zip);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ext.zip", ex -> {
            ex.getResponseHeaders().add("Content-Length", String.valueOf(zip.length));
            ex.sendResponseHeaders(200, zip.length);
            ex.getResponseBody().write(zip);
            ex.close();
        });
        server.createContext("/ext.zip.sha256", ex -> {
            byte[] body = (sha + "  ext.zip\n").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            asrExtProps.setUrls(List.of(base + "/ext.zip"));
            asrExtProps.setSha256("");
            PortableAsrExtensionService.StatusVO st = asrExt.startInstall();
            assertTrue(st.state().equals("DOWNLOADING") || st.state().equals("VERIFYING") || st.installed());
            st = waitAsrExtTerminal();
            assertTrue(st.installed(), "应下载安装成功: " + st.error());
            assertEquals("test-dl-2", st.version());
            assertTrue(st.localActive());
            asrExt.uninstall();
            asrExtProps.setUrls(List.of());
        } finally {
            server.stop(0);
        }
    }

    private PortableAsrExtensionService.StatusVO waitAsrExtTerminal() throws Exception {
        PortableAsrExtensionService.StatusVO st = asrExt.status();
        for (int i = 0; i < 150; i++) {
            if (!List.of("DOWNLOADING", "VERIFYING", "EXTRACTING").contains(st.state())) {
                return st;
            }
            Thread.sleep(100);
            st = asrExt.status();
        }
        return st;
    }

    private static byte[] fakeExtensionZip(String version) throws Exception {
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bout)) {
            zos.putNextEntry(new ZipEntry("asr-extension.json"));
            zos.write(("{\"version\":\"" + version + "\",\"entry\":\"sidecar/dummy.exe\",\"workDir\":\"\",\"args\":[]}")
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("sidecar/dummy.exe"));
            zos.write(new byte[]{1, 2, 3});
            zos.closeEntry();
        }
        return bout.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
    }

    private CreatorSubscription sub(long userId, String uid, LocalDateTime lastChecked, LocalDateTime backoff, int enabled) {
        CreatorSubscription s = new CreatorSubscription();
        s.setUserId(userId);
        s.setPlatform("bilibili");
        s.setCreatorUid(uid);
        s.setCreatorName(uid);
        s.setEnabled(enabled);
        s.setBaselineDone(1);
        s.setLastCheckedAt(lastChecked);
        s.setBackoffUntil(backoff);
        s.setPinned(0);
        s.setCreatedAt(LocalDateTime.now());
        subMapper.insert(s);
        return s;
    }
}
