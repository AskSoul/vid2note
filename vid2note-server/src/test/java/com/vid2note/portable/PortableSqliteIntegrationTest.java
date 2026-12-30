package com.vid2note.portable;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.sun.net.httpserver.HttpServer;
import com.vid2note.asr.PortableAsrExtensionProperties;
import com.vid2note.asr.PortableAsrExtensionService;
import com.vid2note.auth.LoginUser;
import com.vid2note.config.SchemaMigration;
import com.vid2note.follow.CollectionSubscriptionMapper;
import com.vid2note.follow.CollectionVideoMapper;
import com.vid2note.follow.CreatorSubscription;
import com.vid2note.follow.CreatorSubscriptionMapper;
import com.vid2note.follow.SubscriptionVideo;
import com.vid2note.follow.SubscriptionVideoMapper;
import com.vid2note.task.TaskPageQuery;
import com.vid2note.task.TaskQueryService;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.task.dto.CategoryCountsVO;
import com.vid2note.task.dto.TaskVO;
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
    CollectionSubscriptionMapper colSubMapper;
    @Autowired
    CollectionVideoMapper colVideoMapper;
    @Autowired
    UserUiPrefMapper prefMapper;
    @Autowired
    VideoTaskMapper taskMapper;
    @Autowired
    TaskQueryService taskQueryService;
    @Autowired
    PortableAsrExtensionService asrExt;
    @Autowired
    PortableAsrExtensionProperties asrExtProps;
    @Autowired
    ProviderService providerService;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM collection_video");
        jdbc.update("DELETE FROM collection_subscription");
        jdbc.update("DELETE FROM subscription_video");
        jdbc.update("DELETE FROM creator_subscription");
        jdbc.update("DELETE FROM user_ui_pref");
        jdbc.update("DELETE FROM video_task");
    }

    @Test
    void 建表29张且开启WAL并跳过MySQL迁移器() throws Exception {
        Integer tables = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", Integer.class);
        assertEquals(29, tables);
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
    void 合集去重只在合集条目未读时生效_已读忽略排队均不隐藏创作者未读() {
        CreatorSubscription s = sub(1L, "u-col", LocalDateTime.now(), null, 1);
        LocalDateTime now = LocalDateTime.now();
        for (String vid : List.of("BVunreadCol", "BVviewedCol", "BVskippedCol", "BVqueuedCol",
                "BVbaselineCol", "BVother")) {
            assertEquals(1, videoMapper.insertIgnore(s.getId(), vid, "https://www.bilibili.com/video/" + vid, vid,
                    null, null, null, SubscriptionVideo.STATE_NEW));
        }
        // 合集订阅含 6 条重叠视频：仅 BVunreadCol 是未读 new（state='new' AND viewed_at IS NULL）
        jdbc.update("INSERT INTO collection_subscription (user_id, platform, collection_type, collection_id, collection_name, enabled, baseline_done) "
                + "VALUES (1, 'bilibili', 'season', '4001', '合集', 1, 1)");
        Long csId = jdbc.queryForObject("SELECT id FROM collection_subscription WHERE collection_id='4001'", Long.class);
        String viewTime = "2026-12-27 12:00:00";
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state, viewed_at) VALUES (?, 'BVunreadCol', 'new', NULL)", csId);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state, viewed_at) VALUES (?, 'BVviewedCol', 'new', ?)", csId, viewTime);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state) VALUES (?, 'BVskippedCol', 'skipped')", csId);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state) VALUES (?, 'BVqueuedCol', 'queued')", csId);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state) VALUES (?, 'BVbaselineCol', 'baseline')", csId);
        // 已忽略窗口外：BVcolOld + BVoldViewed 在合集里（前者集体条目未读、后者已读），BVoldOther 不在合集
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state, viewed_at) VALUES (?, 'BVcolOld', 'new', NULL)", csId);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state, viewed_at) VALUES (?, 'BVoldViewed', 'new', ?)", csId, viewTime);
        insertOldSkipped(s.getId(), "BVcolOld", "旧合集未读", now.minusDays(40));
        insertOldSkipped(s.getId(), "BVoldViewed", "旧合集已读", now.minusDays(40));
        insertOldSkipped(s.getId(), "BVoldOther", "旧普通", now.minusDays(40));

        // 默认（includeCollectionVideos=false）：仅合集条目"未读 new"隐藏；已读/已忽略/已排队/baseline 不隐藏
        List<String> hidden = videoMapper.listForInbox(1L, 50, 30, false, false).stream()
                .map(SubscriptionVideo::getVideoId).toList();
        assertEquals(5, hidden.size(), "合集未读条目被去重隐藏，其余创作者未读保留: " + hidden);
        assertTrue(hidden.containsAll(List.of("BVviewedCol", "BVskippedCol", "BVqueuedCol", "BVbaselineCol", "BVother")));
        assertFalse(hidden.contains("BVunreadCol"), "合集条目未读 new 仍去重隐藏");
        List<String> shown = videoMapper.listForInbox(1L, 50, 30, false, true).stream()
                .map(SubscriptionVideo::getVideoId).toList();
        assertEquals(6, shown.size(), "开启 includeCollectionVideos 后全部创作者 new 显示: " + shown);
        assertTrue(shown.contains("BVunreadCol"));

        // 未读计数口径一致：只扣掉合集未读 new 的那 1 条
        assertEquals(5, videoMapper.countNewForSub(s.getId(), false));
        assertEquals(6, videoMapper.countNewForSub(s.getId(), true));
        assertEquals(5, subMapper.countNewByUser(1L, false));
        assertEquals(6, subMapper.countNewByUser(1L, true));
        // 已忽略窗口计数同口径：BVcolOld（合集未读）隐藏，BVoldViewed（合集已读）与 BVoldOther 计入
        assertEquals(2L, videoMapper.countSkippedOlderThan(1L, 30, false));
        assertEquals(3L, videoMapper.countSkippedOlderThan(1L, 30, true));
    }

    private void insertOldSkipped(long subId, String videoId, String title, LocalDateTime createdAt) {
        SubscriptionVideo old = new SubscriptionVideo();
        old.setSubscriptionId(subId);
        old.setVideoId(videoId);
        old.setTitle(title);
        old.setState(SubscriptionVideo.STATE_SKIPPED);
        old.setTitleVerified(1);
        old.setCreatedAt(createdAt);
        old.setUpdatedAt(createdAt);
        videoMapper.insert(old);
    }

    @Test
    void 工作台合集视频任务过滤在SQLite生效且默认不过滤() {
        VideoTask normal = new VideoTask();
        normal.setUserId(1L);
        normal.setTaskType(VideoTask.TYPE_LINK);
        normal.setPlatform("bilibili");
        normal.setTitle("普通任务");
        normal.setStatus("DONE");
        normal.setArchived(0);
        normal.setCreatedAt(LocalDateTime.now());
        normal.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(normal);
        VideoTask fromCol = new VideoTask();
        fromCol.setUserId(1L);
        fromCol.setTaskType(VideoTask.TYPE_LINK);
        fromCol.setPlatform("bilibili");
        fromCol.setTitle("合集视频任务");
        fromCol.setStatus("DONE");
        fromCol.setArchived(0);
        fromCol.setCreatedAt(LocalDateTime.now());
        fromCol.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(fromCol);
        jdbc.update("INSERT INTO collection_subscription (user_id, platform, collection_type, collection_id, collection_name, enabled, baseline_done) "
                + "VALUES (1, 'bilibili', 'season', '4002', '合集2', 1, 1)");
        Long csId = jdbc.queryForObject("SELECT id FROM collection_subscription WHERE collection_id='4002'", Long.class);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state, task_id) VALUES (?, 'BVtask', 'queued', ?)",
                csId, fromCol.getId());
        LoginUser user = new LoginUser(1L, "local@vid2note", "ADMIN");
        Page<TaskVO> all = taskQueryService.page(user, new TaskPageQuery("ALL", 1, 20, false, null, null, false, false));
        assertEquals(2, all.getTotal(), "默认（旧前端不传参数）不过滤");
        Page<TaskVO> filtered = taskQueryService.page(user, new TaskPageQuery("ALL", 1, 20, false, null, null, false, true));
        assertEquals(1, filtered.getTotal());
        assertEquals("普通任务", filtered.getRecords().get(0).title());
        CategoryCountsVO counts = taskQueryService.categoryCounts(user, new com.vid2note.task.TaskCategoryQuery(null, false, null, null, false, true));
        assertEquals(1, counts.total());
    }

    @Test
    void 工作台只查manual来源任务_频道模式不受限() {
        VideoTask manual = new VideoTask();
        manual.setUserId(1L);
        manual.setTaskType(VideoTask.TYPE_LINK);
        manual.setPlatform("bilibili");
        manual.setTitle("手动普通任务");
        manual.setStatus("DONE");
        manual.setArchived(0);
        manual.setTaskOrigin(VideoTask.ORIGIN_MANUAL);
        manual.setAuthorId("u-shared");
        manual.setCreatedAt(LocalDateTime.now());
        manual.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(manual);

        VideoTask channel = new VideoTask();
        channel.setUserId(1L);
        channel.setTaskType(VideoTask.TYPE_LINK);
        channel.setPlatform("bilibili");
        channel.setTitle("频道任务");
        channel.setStatus("DONE");
        channel.setArchived(0);
        channel.setTaskOrigin(VideoTask.ORIGIN_CHANNEL);
        channel.setAuthorId("u-shared");
        channel.setCreatedAt(LocalDateTime.now());
        channel.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(channel);

        VideoTask collection = new VideoTask();
        collection.setUserId(1L);
        collection.setTaskType(VideoTask.TYPE_LINK);
        collection.setPlatform("bilibili");
        collection.setTitle("合集任务");
        collection.setStatus("DONE");
        collection.setArchived(0);
        collection.setTaskOrigin(VideoTask.ORIGIN_COLLECTION);
        collection.setCreatedAt(LocalDateTime.now());
        collection.setUpdatedAt(LocalDateTime.now());
        taskMapper.insert(collection);

        LoginUser user = new LoginUser(1L, "local@vid2note", "ADMIN");
        Page<TaskVO> manualOnly = taskQueryService.page(user,
                new TaskPageQuery("ALL", 1, 20, false, null, null, false, false, VideoTask.ORIGIN_MANUAL));
        assertEquals(1, manualOnly.getTotal());
        assertEquals("手动普通任务", manualOnly.getRecords().get(0).title());
        assertEquals(VideoTask.ORIGIN_MANUAL, manualOnly.getRecords().get(0).taskOrigin());
        assertEquals(1, taskQueryService.categoryCounts(user,
                new com.vid2note.task.TaskCategoryQuery(null, false, null, null, false, false,
                        VideoTask.ORIGIN_MANUAL)).total());

        Page<TaskVO> channelPage = taskQueryService.page(user,
                new TaskPageQuery("ALL", 1, 20, false, null, "u-shared", false, false, null));
        assertEquals(2, channelPage.getTotal(), "频道模式按 author_id 显示（含频道/手动任务，不套 manual-only）");
        Page<TaskVO> allOrigins = taskQueryService.page(user,
                new TaskPageQuery("ALL", 1, 20, false, null, null, false, false));
        assertEquals(3, allOrigins.getTotal(), "不传 taskOrigin 保持兼容全量");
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

    @Test
    void 已查看标记与批量已读在SQLite生效() {
        CreatorSubscription s = sub(1L, "u-viewed", null, null, 1);
        LocalDateTime now = LocalDateTime.now();
        assertEquals(1, videoMapper.insertIgnore(s.getId(), "BVv1", "https://www.bilibili.com/video/BVv1", "视频1",
                null, null, null, SubscriptionVideo.STATE_NEW));
        assertEquals(1, videoMapper.insertIgnore(s.getId(), "BVv2", "https://www.bilibili.com/video/BVv2", "视频2",
                null, null, null, SubscriptionVideo.STATE_NEW));
        Long id1 = jdbc.queryForObject("SELECT id FROM subscription_video WHERE video_id='BVv1'", Long.class);
        Long id2 = jdbc.queryForObject("SELECT id FROM subscription_video WHERE video_id='BVv2'", Long.class);
        assertEquals(2, videoMapper.countNewForSub(s.getId(), true));
        assertEquals(2, subMapper.countNewByUser(1L, true));
        assertEquals(1, videoMapper.markViewed(id1, now));
        assertEquals(0, videoMapper.markViewed(id1, now), "已查看幂等");
        assertEquals(1, videoMapper.countNewForSub(s.getId(), true));
        assertEquals(1, subMapper.countNewByUser(1L, true));
        // 跳过 state 切回 new 清空 viewed_at（即使仍是 new，markState 也会清已查看）
        videoMapper.markState(id1, SubscriptionVideo.STATE_SKIPPED);
        videoMapper.markState(id1, SubscriptionVideo.STATE_NEW);
        assertEquals(2, videoMapper.countNewForSub(s.getId(), true), "切回 new 清空 viewed_at 恢复未读");
        assertEquals(1, videoMapper.markViewedForUser(1L, List.of(id2), now));
        assertEquals(1, videoMapper.countNewForSub(s.getId(), true), "只标 id2 后 id1 仍未读");
        assertEquals(1, videoMapper.markViewedForUser(1L, null, now));
        assertEquals(0, videoMapper.countNewForSub(s.getId(), true));
        assertEquals(0, subMapper.countNewByUser(1L, true));

        jdbc.update("INSERT INTO collection_subscription (user_id, platform, collection_type, collection_id, collection_name, enabled, baseline_done) "
                + "VALUES (1, 'bilibili', 'season', '4900', '合集', 1, 1)");
        Long csId = jdbc.queryForObject("SELECT id FROM collection_subscription WHERE collection_id='4900'", Long.class);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state) VALUES (?, 'BVc1', 'new')", csId);
        jdbc.update("INSERT INTO collection_video (collection_subscription_id, video_id, state) VALUES (?, 'BVc2', 'new')", csId);
        Long c1 = jdbc.queryForObject("SELECT id FROM collection_video WHERE video_id='BVc1'", Long.class);
        assertEquals(2, colVideoMapper.countUnreadNewBySub(csId));
        assertEquals(2, colSubMapper.countNewByUser(1L));
        assertEquals(1, colVideoMapper.markViewed(c1, now));
        assertEquals(1, colVideoMapper.countUnreadNewBySub(csId));
        assertEquals(1, colVideoMapper.markViewedForUser(1L, csId, null, now));
        assertEquals(0, colVideoMapper.countUnreadNewBySub(csId));
        assertEquals(0, colSubMapper.countNewByUser(1L));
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
