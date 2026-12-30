package com.vid2note.follow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.TaskVoAssembler;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.task.dto.TaskVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 合集订阅服务（2026-12-26）：
 * - 独立于创作者订阅（creator_subscription / subscription_video 完全不动）；
 * - 只探测新条目，不自动创建任务；用户在合集详情逐条点「生成」才进入现有任务流水线；
 * - 首次订阅建立基线（存量记 baseline 仅用于去重），可回填最近 N 条为 backlog；
 * - 检查/回填单次最多 CollectionListProbe.MAX_ENTRIES 条；失败 30 分钟退避，正常 10 分钟冷却。
 */
@Service
public class CollectionFollowService {

    private static final Logger log = LoggerFactory.getLogger(CollectionFollowService.class);
    private static final int COOLDOWN_MIN = 10;
    private static final int BACKOFF_MIN = 30;
    private static final int MAX_CHECK_PER_PAGE = 10;
    private static final long CHECK_SPACE_MS = 1_000L;
    private static final int BACKFILL_MAX = 50;

    private final CollectionSubscriptionMapper subMapper;
    private final CollectionVideoMapper videoMapper;
    private final CollectionListProbe probe;
    private final TaskService taskService;
    private final FollowTaskService followTaskService;
    private final VideoTaskMapper taskMapper;
    private final TaskVoAssembler voMapper;
    /** 编程式事务模板：仅包裹数据库写入；yt-dlp/HTTP 探测与 Thread.sleep 必须留在事务外 */
    private final TransactionTemplate txTemplate;
    private final Set<Long> checkingInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ExecutorService checkWorker =
            java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "collection-check");
                t.setDaemon(true);
                return t;
            });

    public CollectionFollowService(CollectionSubscriptionMapper subMapper, CollectionVideoMapper videoMapper,
                                   CollectionListProbe probe, TaskService taskService,
                                   FollowTaskService followTaskService, VideoTaskMapper taskMapper,
                                   TaskVoAssembler voMapper, PlatformTransactionManager txManager) {
        this.subMapper = subMapper;
        this.videoMapper = videoMapper;
        this.probe = probe;
        this.taskService = taskService;
        this.followTaskService = followTaskService;
        this.taskMapper = taskMapper;
        this.voMapper = voMapper;
        this.txTemplate = new TransactionTemplate(txManager);
    }

    /* ==================== 解析 / 订阅 CRUD ==================== */

    /** 粘贴合集/播放列表链接 → 解析并校验可访问性（不写库）。 */
    public CollectionDtos.ResolveVO resolve(long userId, String rawUrl) {
        CollectionUrlParser.Parsed p = CollectionUrlParser.parse(rawUrl);
        CollectionListProbe.Meta m = probe.resolve(p.platform(), p.collectionType(), p.collectionId(),
                p.ownerUid(), userId);
        CollectionDtos.ResolveVO vo = new CollectionDtos.ResolveVO();
        vo.platform = p.platform();
        vo.collectionType = p.collectionType();
        vo.collectionId = p.collectionId();
        vo.ownerUid = p.ownerUid();
        vo.ownerName = m.ownerName();
        vo.collectionName = m.name();
        vo.cover = m.cover();
        vo.total = m.total();
        vo.sourceUrl = p.sourceUrl();
        return vo;
    }

    public List<CollectionDtos.SubVO> listSubs(long userId) {
        List<CollectionSubscription> subs = subMapper.listByUser(userId);
        List<CollectionDtos.SubVO> out = new ArrayList<>(subs.size());
        for (CollectionSubscription s : subs) out.add(toSubVO(s));
        return out;
    }

    public CollectionDtos.SubVO getSub(long userId, long subId) {
        return toSubVO(ownSub(userId, subId));
    }

    public CollectionDtos.SubVO addCollection(long userId, CollectionDtos.AddReq req) {
        CollectionUrlParser.Parsed parsed = CollectionUrlParser.parse(req == null ? null : req.sourceUrl());
        if (subMapper.countExisting(userId, parsed.platform(), parsed.collectionType(), parsed.collectionId()) > 0) {
            throw new BizException("已经订阅过这个合集了");
        }
        CollectionSubscription s = buildSubscription(userId, parsed, req);
        txTemplate.executeWithoutResult(tx -> subMapper.insert(s));
        List<CollectionListProbe.Entry> entries = null;
        try {
            entries = baseline(s, userId);
        } catch (BizException e) {
            markCheckError(s, e.getMessage());
            log.warn("合集基线建立失败（不影响订阅本身）: sub={} {}: {}", s.getId(), s.getCollectionId(), e.getMessage());
        }
        int backfill = req == null || req.backfill() == null ? 0 : Math.min(Math.max(req.backfill(), 0), BACKFILL_MAX);
        if (entries != null && backfill > 0) promoteLatest(s, entries, backfill);
        return toSubVO(s);
    }

    private CollectionSubscription buildSubscription(long userId, CollectionUrlParser.Parsed parsed,
                                                     CollectionDtos.AddReq req) {
        CollectionSubscription s = new CollectionSubscription();
        s.setUserId(userId);
        s.setPlatform(parsed.platform());
        s.setCollectionType(parsed.collectionType());
        s.setCollectionId(parsed.collectionId());
        s.setSourceUrl(parsed.sourceUrl());
        s.setOwnerUid(parsed.ownerUid());
        s.setCollectionName(clip(req == null ? null : req.collectionName(), 255));
        s.setOwnerName(clip(req == null ? null : req.ownerName(), 255));
        s.setCover(clip(req == null ? null : req.cover(), 1024));
        s.setEnabled(1);
        s.setBaselineDone(0);
        s.setCreatedAt(LocalDateTime.now());
        s.setUpdatedAt(LocalDateTime.now());
        if (s.getCollectionName() == null || s.getOwnerName() == null || s.getCover() == null) {
            try {
                CollectionListProbe.Meta m = probe.resolve(parsed.platform(), parsed.collectionType(),
                        parsed.collectionId(), parsed.ownerUid(), userId);
                if (s.getCollectionName() == null) s.setCollectionName(clip(m.name(), 255));
                if (s.getOwnerName() == null) s.setOwnerName(clip(m.ownerName(), 255));
                if (s.getCover() == null) s.setCover(clip(m.cover(), 1024));
            } catch (Exception e) {
                log.warn("合集元信息补查失败（不阻断订阅）: {}: {}", parsed.sourceUrl(), e.getMessage());
            }
        }
        if (s.getCollectionName() == null) s.setCollectionName("合集 " + parsed.collectionId());
        return s;
    }

    @Transactional
    public void removeSub(LoginUser user, long subId, String generatedTaskAction, String groupMode) {
        CollectionSubscription s = ownSub(user.id(), subId);
        followTaskService.handleCollectionCancel(user, s, generatedTaskAction, groupMode);
        videoMapper.delete(Wrappers.<CollectionVideo>lambdaQuery()
                .eq(CollectionVideo::getCollectionSubscriptionId, s.getId()));
        subMapper.deleteById(s.getId());
    }

    @Transactional
    public CollectionDtos.SubVO setEnabled(long userId, long subId, boolean enabled) {
        CollectionSubscription s = ownSub(userId, subId);
        s.setEnabled(enabled ? 1 : 0);
        s.setUpdatedAt(LocalDateTime.now());
        subMapper.updateById(s);
        return toSubVO(s);
    }

    public int newCount(long userId) {
        return subMapper.countNewByUser(userId);
    }

    /* ==================== 基线 / 回填 ==================== */

    private List<CollectionListProbe.Entry> baseline(CollectionSubscription s, long userId) {
        CollectionListProbe.Snapshot snap = probe.fetch(s.getPlatform(), s.getCollectionType(),
                s.getCollectionId(), s.getOwnerUid(), userId, CollectionListProbe.MAX_ENTRIES);
        applyMeta(s, snap.meta());
        txTemplate.executeWithoutResult(tx -> {
            insertBaselineEntries(s, snap.entries());
            s.setBaselineDone(1);
            s.setLastCheckedAt(LocalDateTime.now());
            s.setBackoffUntil(null);
            s.setLastResult("ok: 基线已建立（" + snap.entries().size() + " 条）");
            s.setUpdatedAt(LocalDateTime.now());
            subMapper.updateById(s);
        });
        return snap.entries();
    }

    private void insertBaselineEntries(CollectionSubscription s, List<CollectionListProbe.Entry> entries) {
        for (CollectionListProbe.Entry e : entries) {
            videoMapper.insertIgnore(newRow(s.getId(), s.getPlatform(), e, CollectionVideo.STATE_BASELINE));
        }
    }

    private void applyMeta(CollectionSubscription s, CollectionListProbe.Meta meta) {
        if (meta == null) return;
        boolean changed = false;
        if (meta.name() != null && !meta.name().isBlank() && !meta.name().equals(s.getCollectionName())) {
            s.setCollectionName(clip(meta.name(), 255));
            changed = true;
        }
        if (meta.ownerName() != null && !meta.ownerName().isBlank() && !meta.ownerName().equals(s.getOwnerName())) {
            s.setOwnerName(clip(meta.ownerName(), 255));
            changed = true;
        }
        if (meta.cover() != null && !meta.cover().isBlank() && !meta.cover().equals(s.getCover())) {
            s.setCover(clip(meta.cover(), 1024));
            changed = true;
        }
        if (changed) s.setUpdatedAt(LocalDateTime.now());
    }

    private int promoteLatest(CollectionSubscription s, List<CollectionListProbe.Entry> entries, int want) {
        LocalDateTime now = LocalDateTime.now();
        int done = txTemplate.execute(tx -> {
            int d = 0;
            for (int i = entries.size() - 1; i >= 0 && d < want; i--) {
                CollectionListProbe.Entry e = entries.get(i);
                if (videoMapper.promoteToBacklogAt(s.getId(), e.videoId(), now) > 0) {
                    fillFromEntry(s.getId(), e);
                    d++;
                }
            }
            return d;
        });
        return done;
    }

    private void fillFromEntry(long subId, CollectionListProbe.Entry e) {
        videoMapper.fillMissingFromList(subId, e.videoId(), clip(e.title(), 512), clip(e.cover(), 1024),
                e.duration() == null ? null : BigDecimal.valueOf(e.duration()),
                toLocalTime(e.publishEpoch()), e.entryIndex());
    }

    /** 手动回填：从合集最新一条往更早补（baseline 提级 / 缺失补录为 backlog），最多 want 条。 */
    public CollectionDtos.CheckResult backfillForUser(long userId, long subId, int n) {
        CollectionSubscription s = ownSub(userId, subId);
        int want = Math.min(Math.max(n, 1), BACKFILL_MAX);
        CollectionListProbe.Snapshot snap;
        try {
            snap = probe.fetch(s.getPlatform(), s.getCollectionType(), s.getCollectionId(), s.getOwnerUid(),
                    userId, CollectionListProbe.MAX_ENTRIES);
        } catch (BizException e) {
            throw new BizException("回填失败：" + e.getMessage());
        }
        Map<String, String> existing = new HashMap<>();
        for (CollectionVideo v : videoMapper.listAll(s.getId())) existing.put(v.getVideoId(), v.getState());
        int added = promoteFromSnapshot(s, snap.entries(), existing, want);
        String msg = added > 0 ? "回填完成，新增 " + added + " 条"
                : "回填完成：没有可继续回填的条目（都已在列表中或已到合集末尾）";
        return new CollectionDtos.CheckResult(s.getId(), added, snap.entries().size(), msg);
    }

    private int promoteFromSnapshot(CollectionSubscription s, List<CollectionListProbe.Entry> entries,
                                    Map<String, String> existing, int want) {
        int count = txTemplate.execute(tx -> {
            int c = 0;
            for (int i = entries.size() - 1; i >= 0 && c < want; i--) {
                CollectionListProbe.Entry e = entries.get(i);
                String state = existing.get(e.videoId());
                if (state == null) {
                    if (videoMapper.insertIgnore(newRow(s.getId(), s.getPlatform(), e, CollectionVideo.STATE_BACKLOG)) > 0) c++;
                } else if (CollectionVideo.STATE_BASELINE.equals(state)) {
                    if (videoMapper.promoteToBacklogAt(s.getId(), e.videoId(), LocalDateTime.now()) > 0) {
                        fillFromEntry(s.getId(), e);
                        c++;
                    }
                }
            }
            return c;
        });
        return count;
    }

    /* ==================== 检查（只探测） ==================== */

    public CollectionDtos.CheckResult checkOne(long userId, long subId) {
        return checkOne(userId, subId, false);
    }

    public CollectionDtos.CheckResult checkOne(long userId, long subId, boolean force) {
        CollectionSubscription s = ownSub(userId, subId);
        if (s.getEnabled() != null && s.getEnabled() == 0) {
            throw new BizException("该合集订阅已停用");
        }
        if (!force) {
            if (s.getBackoffUntil() != null && s.getBackoffUntil().isAfter(LocalDateTime.now())) {
                throw new BizException("刚刚检查失败，请稍后再试");
            }
            if (s.getLastCheckedAt() != null
                    && s.getLastCheckedAt().isAfter(LocalDateTime.now().minusMinutes(COOLDOWN_MIN))) {
                throw new BizException("刚刚检查过，请稍后再试");
            }
        }
        if (!checkingInFlight.add(subId)) {
            throw new BizException("正在检查中，请稍候");
        }
        try {
            return doCheck(s, userId, s.getBaselineDone() == null || s.getBaselineDone() == 0);
        } finally {
            checkingInFlight.remove(subId);
        }
    }

    private CollectionDtos.CheckResult doCheck(CollectionSubscription s, long userId, boolean initial) {
        CollectionListProbe.Snapshot snap;
        try {
            snap = probe.fetch(s.getPlatform(), s.getCollectionType(), s.getCollectionId(), s.getOwnerUid(),
                    userId, CollectionListProbe.MAX_ENTRIES);
        } catch (BizException e) {
            markCheckError(s, e.getMessage());
            throw e;
        }
        s.setLastCheckedAt(LocalDateTime.now());
        s.setBackoffUntil(null);
        applyMeta(s, snap.meta());
        if (initial) {
            insertBaselineEntries(s, snap.entries());
            s.setBaselineDone(1);
            s.setLastResult("ok: 基线已建立（" + snap.entries().size() + " 条）");
            s.setUpdatedAt(LocalDateTime.now());
            subMapper.updateById(s);
            return new CollectionDtos.CheckResult(s.getId(), 0, snap.entries().size(), s.getLastResult());
        }
        int added = insertFreshEntries(s, snap.entries());
        String msg = added > 0 ? "ok: 发现 " + added + " 个新视频" : "ok: 暂无更新";
        s.setLastResult(msg);
        s.setUpdatedAt(LocalDateTime.now());
        subMapper.updateById(s);
        return new CollectionDtos.CheckResult(s.getId(), added, snap.entries().size(), msg);
    }

    private int insertFreshEntries(CollectionSubscription s, List<CollectionListProbe.Entry> entries) {
        Set<String> known = new HashSet<>(videoMapper.listKnownVideoIds(s.getId()));
        int added = 0;
        for (CollectionListProbe.Entry e : entries) {
            if (known.contains(e.videoId())) continue;
            if (videoMapper.insertIgnore(newRow(s.getId(), s.getPlatform(), e, CollectionVideo.STATE_NEW)) > 0) added++;
        }
        return added;
    }

    private void markCheckError(CollectionSubscription s, String message) {
        s.setLastCheckedAt(LocalDateTime.now());
        s.setLastResult("error: " + clip(message, 500));
        s.setBackoffUntil(LocalDateTime.now().plusMinutes(BACKOFF_MIN));
        s.setUpdatedAt(LocalDateTime.now());
        txTemplate.executeWithoutResult(tx -> subMapper.updateById(s));
    }

    /** 批量检查所有到期的启用合集订阅：B站串行限频，YouTube 2 路并行；单个失败不影响其它。 */
    public CollectionDtos.CheckDueResult checkDue(long userId) {
        return checkDue(userId, false);
    }

    /**
     * @param force 手动「检查更新」=true（#106）：全部启用合集订阅，绕过冷却/退避/每页上限；
     *   自动检查传 false 保持原逻辑；在途跳过不算失败，成功清 backoff、失败记录退避。
     */
    public CollectionDtos.CheckDueResult checkDue(long userId, boolean force) {
        List<CollectionSubscription> due = force ? subMapper.listEnabledAll(userId)
                : subMapper.listDue(userId, COOLDOWN_MIN, MAX_CHECK_PER_PAGE);
        if (due.isEmpty()) {
            return new CollectionDtos.CheckDueResult(0, 0, 0, List.of());
        }
        List<CollectionDtos.SubCheckVO> results = new ArrayList<>();
        List<CollectionSubscription> bili = new ArrayList<>();
        List<CollectionSubscription> yt = new ArrayList<>();
        for (CollectionSubscription s : due) {
            if (Platforms.BILIBILI.equals(s.getPlatform())) bili.add(s);
            else yt.add(s);
        }
        checkSerial(bili, userId, results);
        checkParallel(yt, userId, results);
        int added = 0;
        int failed = 0;
        for (CollectionDtos.SubCheckVO vo : results) {
            if (vo.error() != null) failed++;
            added += vo.added() == null ? 0 : vo.added();
        }
        return new CollectionDtos.CheckDueResult(results.size(), added, failed, results);
    }

    private void checkSerial(List<CollectionSubscription> subs, long userId, List<CollectionDtos.SubCheckVO> out) {
        for (int i = 0; i < subs.size(); i++) {
            out.add(runDueCheck(subs.get(i), userId));
            if (i < subs.size() - 1) {
                try {
                    Thread.sleep(CHECK_SPACE_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void checkParallel(List<CollectionSubscription> subs, long userId, List<CollectionDtos.SubCheckVO> out) {
        if (subs.isEmpty()) return;
        List<java.util.concurrent.CompletableFuture<Void>> fs = new ArrayList<>();
        for (CollectionSubscription s : subs) {
            fs.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                CollectionDtos.SubCheckVO vo = runDueCheck(s, userId);
                synchronized (out) {
                    out.add(vo);
                }
            }, checkWorker));
        }
        try {
            java.util.concurrent.CompletableFuture.allOf(
                    fs.toArray(new java.util.concurrent.CompletableFuture[0])).join();
        } catch (Exception e) {
            log.debug("合集批量检查等待异常（忽略）: {}", e.getMessage());
        }
    }

    private CollectionDtos.SubCheckVO runDueCheck(CollectionSubscription s, long userId) {
        long id = s.getId();
        if (!checkingInFlight.add(id)) {
            return new CollectionDtos.SubCheckVO(id, s.getCollectionName(), s.getPlatform(), 0,
                    "skip: 正在检查中", null);
        }
        try {
            CollectionDtos.CheckResult r = doCheck(s, userId,
                    s.getBaselineDone() == null || s.getBaselineDone() == 0);
            return new CollectionDtos.SubCheckVO(id, s.getCollectionName(), s.getPlatform(),
                    r.added(), r.message(), null);
        } catch (Exception e) {
            String msg = e instanceof BizException ? e.getMessage()
                    : "检查失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            log.warn("合集批量检查失败（不影响其它订阅）: sub={} {}: {}", id, s.getCollectionName(), msg);
            if (!(e instanceof BizException)) {
                try {
                    markCheckError(s, msg);
                } catch (Exception ignored) {
                    /* 记录失败不影响返回 */
                }
            }
            return new CollectionDtos.SubCheckVO(id, s.getCollectionName(), s.getPlatform(), 0, null, msg);
        } finally {
            checkingInFlight.remove(id);
        }
    }

    /* ==================== 条目 / 任务生成 ==================== */

    /** 合集已生成的任务列表（合集详情页顶部任务网格用；只返回未删除且归属当前用户的任务）。 */
    public List<TaskVO> listTasks(long userId, long subId) {
        CollectionSubscription s = ownSub(userId, subId);
        List<Long> taskIds = new ArrayList<>();
        for (CollectionVideo v : videoMapper.listAll(s.getId())) {
            if (v.getTaskId() != null && !taskIds.contains(v.getTaskId())) taskIds.add(v.getTaskId());
        }
        if (taskIds.isEmpty()) return List.of();
        List<VideoTask> tasks = taskMapper.selectBatchIds(taskIds);
        if (tasks == null || tasks.isEmpty()) return List.of();
        List<VideoTask> alive = new ArrayList<>();
        for (VideoTask t : tasks) {
            if (t.getUserId() != null && t.getUserId() == userId && !TaskStatus.DELETED.equals(t.getStatus())) {
                alive.add(t);
            }
        }
        alive.sort(java.util.Comparator.comparing(VideoTask::getCreatedAt,
                        java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder()))
                .thenComparing(VideoTask::getId, java.util.Comparator.reverseOrder()));
        List<TaskVO> out = new ArrayList<>(alive.size());
        for (VideoTask t : alive) out.add(voMapper.toVO(t));
        return out;
    }


    public List<CollectionDtos.EntryVO> listEntries(long userId, long subId, int limit) {
        CollectionSubscription s = ownSub(userId, subId);
        int cap = Math.min(Math.max(limit, 1), 500);
        List<CollectionVideo> rows = videoMapper.listVisible(s.getId(), cap);
        List<CollectionDtos.EntryVO> out = new ArrayList<>(rows.size());
        for (CollectionVideo v : rows) out.add(toEntryVO(v));
        return out;
    }

    @Transactional
    public void setVideoState(long userId, long entryId, String state) {
        CollectionVideo v = ownEntry(userId, entryId);
        LocalDateTime now = FollowViewedSupport.now();
        FollowViewedSupport.apply(state, v.getState(),
                () -> videoMapper.markViewed(v.getId(), now),
                () -> videoMapper.markState(v.getId(), CollectionVideo.STATE_NEW),
                () -> videoMapper.markState(v.getId(), CollectionVideo.STATE_SKIPPED));
    }

    /** 批量标记某合集未读 new 为已查看：all=true 全部；否则只标该合集内 ids 指定的未读行。 */
    @Transactional
    public int markCollectionViewed(long userId, long subId, List<Long> ids, boolean all) {
        ownSub(userId, subId);
        LocalDateTime now = FollowViewedSupport.now();
        if (all) return videoMapper.markViewedForUser(userId, subId, null, now);
        if (ids == null || ids.isEmpty()) return 0;
        return videoMapper.markViewedForUser(userId, subId, ids, now);
    }

    /** 批量标记当前用户所有合集未读 new 为已查看：all=true 全部；否则只标 ids（全局可选）。 */
    @Transactional
    public int markAllCollectionsViewed(long userId, List<Long> ids, boolean all) {
        LocalDateTime now = FollowViewedSupport.now();
        if (all) return videoMapper.markViewedForUser(userId, null, null, now);
        if (ids == null || ids.isEmpty()) return 0;
        return videoMapper.markViewedForUser(userId, null, ids, now);
    }

    @Transactional
    public int skipAllNew(long userId, long subId) {
        CollectionSubscription s = ownSub(userId, subId);
        List<CollectionVideo> list = videoMapper.selectList(Wrappers.<CollectionVideo>lambdaQuery()
                .eq(CollectionVideo::getCollectionSubscriptionId, s.getId())
                .eq(CollectionVideo::getState, CollectionVideo.STATE_NEW));
        for (CollectionVideo v : list) videoMapper.markState(v.getId(), CollectionVideo.STATE_SKIPPED);
        return list.size();
    }

    /**
     * 用合集条目创建任务（手动触发）：幂等返回已有任务；先按用户+规范化视频 URL 去重非删除任务，
     * 避免同一视频在多个合集/重复点击时建出重复任务。是否进入队列/并发上限仍由现有任务流水线控制。
     */
    @Transactional
    public long createTaskFromEntry(long userId, LoginUser user, long entryId, Long templateId) {
        CollectionVideo v = ownEntry(userId, entryId);
        if (CollectionVideo.STATE_QUEUED.equals(v.getState()) && v.getTaskId() != null
                && !taskService.isDeleted(v.getTaskId())) {
            return v.getTaskId();
        }
        if (v.getVideoUrl() == null || v.getVideoUrl().isBlank()) {
            throw new BizException("该条目缺少视频链接，无法创建任务");
        }
        CollectionSubscription s = ownSub(userId, v.getCollectionSubscriptionId());
        long taskId = followTaskService.createTaskFromFollow(user, s.getPlatform(), v.getVideoUrl(), templateId,
                VideoTask.ORIGIN_COLLECTION);
        videoMapper.markQueued(v.getId(), taskId);
        return taskId;
    }

    /* ==================== 内部工具 ==================== */

    private CollectionSubscription ownSub(long userId, long subId) {
        CollectionSubscription s = subMapper.selectById(subId);
        if (s == null || s.getUserId() == null || s.getUserId() != userId) {
            throw new BizException("合集订阅不存在");
        }
        return s;
    }

    private CollectionVideo ownEntry(long userId, long entryId) {
        CollectionVideo v = videoMapper.selectById(entryId);
        if (v == null) throw new BizException("合集条目不存在");
        CollectionSubscription s = subMapper.selectById(v.getCollectionSubscriptionId());
        if (s == null || s.getUserId() == null || s.getUserId() != userId) {
            throw new BizException("无权操作该条目");
        }
        return v;
    }

    private CollectionDtos.SubVO toSubVO(CollectionSubscription s) {
        CollectionDtos.SubVO vo = new CollectionDtos.SubVO();
        vo.id = s.getId();
        vo.platform = s.getPlatform();
        vo.collectionType = s.getCollectionType();
        vo.collectionId = s.getCollectionId();
        vo.collectionName = s.getCollectionName();
        vo.ownerUid = s.getOwnerUid();
        vo.ownerName = s.getOwnerName();
        vo.cover = s.getCover();
        vo.sourceUrl = s.getSourceUrl();
        vo.enabled = s.getEnabled();
        vo.lastCheckedAt = s.getLastCheckedAt();
        vo.lastResult = s.getLastResult();
        vo.backoffUntil = s.getBackoffUntil();
        vo.baselineDone = s.getBaselineDone();
        vo.newCount = videoMapper.countUnreadNewBySub(s.getId());
        vo.entryCount = videoMapper.countVisible(s.getId());
        vo.generatedTaskCount = followTaskService.countCollectionGeneratedTasks(s.getUserId(), s.getId());
        return vo;
    }

    private static CollectionDtos.EntryVO toEntryVO(CollectionVideo v) {
        CollectionDtos.EntryVO vo = new CollectionDtos.EntryVO();
        vo.id = v.getId();
        vo.collectionSubscriptionId = v.getCollectionSubscriptionId();
        vo.videoId = v.getVideoId();
        vo.videoUrl = v.getVideoUrl();
        vo.title = v.getTitle();
        vo.duration = v.getDuration();
        vo.cover = v.getCover();
        vo.publishedAt = v.getPublishedAt();
        vo.entryIndex = v.getEntryIndex();
        vo.state = v.getState();
        vo.taskId = v.getTaskId();
        vo.viewedAt = v.getViewedAt();
        vo.createdAt = v.getCreatedAt();
        return vo;
    }

    private static String videoUrl(String platform, String videoId) {
        if (Platforms.YOUTUBE.equals(platform)) return "https://www.youtube.com/watch?v=" + videoId;
        return "https://www.bilibili.com/video/" + videoId;
    }

    private static CollectionVideo newRow(long subId, String platform, CollectionListProbe.Entry e, String state) {
        CollectionVideo row = new CollectionVideo();
        row.setCollectionSubscriptionId(subId);
        row.setVideoId(clip(e.videoId(), 128));
        row.setVideoUrl(clip(videoUrl(platform, e.videoId()), 1024));
        row.setTitle(clip(e.title(), 512));
        row.setDuration(e.duration() == null ? null : BigDecimal.valueOf(e.duration()));
        row.setCover(clip(e.cover(), 1024));
        row.setPublishedAt(toLocalTime(e.publishEpoch()));
        row.setEntryIndex(e.entryIndex());
        row.setState(state);
        return row;
    }

    private static LocalDateTime toLocalTime(Long epochSeconds) {
        return epochSeconds == null ? null
                : LocalDateTime.ofInstant(Instant.ofEpochSecond(epochSeconds), ZoneId.systemDefault());
    }

    private static String clip(String s, int max) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        return t.length() <= max ? t : t.substring(0, max);
    }
}
