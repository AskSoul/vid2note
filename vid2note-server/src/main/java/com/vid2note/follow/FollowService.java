package com.vid2note.follow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.task.VideoTask;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 关注/追更服务（#47，2026-12-05 用户最终口径）：
 *
 * ★核心语义（用户明确强调、与需求池原稿不同）：
 *  · 订阅只**探测**创作者有没有新视频，**绝不创建任务**——不跑 ASR、不跑总结，零成本；
 *    每个视频都要用户在关注页逐条点「生成」才建任务。
 *  · 因为不建任务，**不需要额度闸门**（原稿的「每日条数/最长时长配额」作废）；
 *    仍保留请求频控（进页才查、冷却/退避），这是防风控不是防花钱。
 *  · 首次关注只建基线（把当前列表记为「已知」），不把存量视频灌进收件箱；
 *    用户想补历史用「回填最近 N 条」（N 默认 10，可在设置里调）。
 */
@Service
public class FollowService {

    private static final Logger log = LoggerFactory.getLogger(FollowService.class);
    /** 单订阅检查冷却：10 分钟内不重复检查 */
    private static final int COOLDOWN_MIN = 10;
    /** 失败退避：连续失败后 30 分钟不再重试 */
    private static final int BACKOFF_MIN = 30;
    /** 单次进页最多检查多少个订阅（串行，避免一次性打爆风控） */
    private static final int MAX_CHECK_PER_PAGE = 10;
    /** 已处理条目的**平台侧存在性探测**节流（2026-12-11 检查提速）：
     *  原来每 10 分钟一轮检查都会对全部 skipped/queued 条目逐条打平台接口，
     *  实测已处理 60 条的订阅单次检查要几十秒（进页检查耗时的绝大部分都在这里）。
     *  现在 6 小时内最多探测一轮；「任务已被删除」的本地判定不受节流影响（每次检查都做）。 */
    private static final int PRUNE_INTERVAL_HOURS = 6;
    /** 单轮平台侧存在性探测的上限（防一次检查被几百条历史拖死；超出的下一轮再查） */
    private static final int PRUNE_PLATFORM_MAX = 30;
    /** 批量检查时相邻检查请求的间隔（沿用原前端 1.5s 收紧到 1s，防 B站 风控） */
    private static final long CHECK_SPACE_MS = 1_000L;
    /** 日常检查只看最近这么多条（判断有无新增足够）。
     *  ★2026-12-06：这个值同时被「基线」使用 —— 订阅时把最近这么多条静默记为 known，
     *  所以**回填扫的深度必须超过它**，否则回填永远只在基线范围内打转，added 恒为 0
     *  （用户看到的就是「回填没反应」）。见 backfillRecent 的 scan 计算。 */
    private static final int CHECK_WINDOW = 20;
    /** 回填扫描深度（2026-12-06）：为了摸到基线之外的历史，一次扫这么多条。
     *  yt-dlp 的 B站 space 列表实测可返回 500~867+ 条，取 200 兼顾「够深」与「不慢」。 */
    private static final int BACKFILL_SCAN = 200;
    /** 回填扫描深度上限（2026-12-15）：渐进回填时扫描深度随已收录数量增长，
     *  保证用户多点几次能继续往更早的历史推进；封顶 500 收敛单次 yt-dlp 请求耗时
     *  （列表超时 30s；B站实测请求 500 可正常返回）。 */
    private static final int BACKFILL_SCAN_MAX = 500;
    /** 用户可选的单次回填上限（与 backfillForUser 的 clamp 一致） */
    private static final int BACKFILL_MAX = 50;
    /**
     * 「已忽略」列表的展示窗口天数（2026-12-06 用户反馈：已忽略会随使用无限增长）。
     * ★记录**不删**——subscription_video 同时承担去重职责（doCheck 用 listKnownVideoIds 判「见过没」），
     * 删了会让用户刚忽略的视频下次检查又变成「新视频」弹出来。只收敛展示窗口。
     */
    private static final int SKIP_VISIBLE_DAYS = 30;
    /** #86 YouTube 标题后台校正（2026-12-13）：一轮里每批取多少条，取完一批再取下一批，直到没有待校正的 */
    private static final int TITLE_FIX_BATCH = 6;
    /** 连续失败这么多条就结束本轮（代理没开 / 被风控时别一直打），之后 TITLE_FIX_COOLDOWN_MIN 内不再触发 */
    private static final int TITLE_FIX_FAIL_STOP = 2;
    private static final int TITLE_FIX_COOLDOWN_MIN = 10;
    /** 校正失败的条目隔多久再轮到它（分钟）：已删除 / 私有的视频每次都失败，不让它每次进页都白打一次视频页 */
    private static final int TITLE_FIX_RETRY_MIN = 30;

    private final CreatorSubscriptionMapper subMapper;
    private final SubscriptionVideoMapper videoMapper;
    private final CreatorListProbe listProbe;
    private final UserSettingMapper settingMapper;
    private final SecretCrypto crypto;
    private final TaskService taskService;
    /** 视频→创作者反查（2026-12-05-5）：B站走官方 view 接口取 owner.mid，YouTube 走 yt-dlp -J */
    private final BilibiliClient bilibiliClient;
    /** 订阅后异步回填（2026-12-06）：回填要扫 200 条列表 + 逐条补详情（B站 每条间隔 120ms），
     *  同步做会让「点订阅」等 5~6 秒。改为：订阅请求只建基线（约 1s）立刻返回，
     *  勾选了回填则在后台跑，前端靠 reols 刷新看到结果。
     *  单线程串行：避免并发回填撞 B站 风控（与检查/回填的手动操作共用同一限制口径）。 */
    private final java.util.concurrent.ExecutorService backfillWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "follow-backfill");
                t.setDaemon(true);
                return t;
            });
    private final YtDlpClient ytDlpClient;
    /** 单次批量检查中正在检查的订阅 id（防止同一订阅被并发触发两次：前端连点/两端同时进页） */
    private final java.util.Set<Long> checkingInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 批量检查 YouTube 用的并行执行器（2026-12-11 提速）：YouTube 走代理单次很慢，
     *  串行会把整批拖到几十秒；B站 仍保持串行+间隔（风控敏感），YouTube 用 2 路并行。 */
    private final java.util.concurrent.ExecutorService checkWorker =
            java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "follow-check");
                t.setDaemon(true);
                return t;
            });
    /** #86 YouTube 标题后台校正（2026-12-13）：视频页探测走代理单条十几秒、还可能被风控拦。
     *  原先放在检查请求里同步做——两条新视频补详情被风控拦掉后就再没重试，动态里一直是黑块封面、
     *  无时长无时间，长标题 / 英文版标题也从不更新。改为：检查 / 回填只落列表自带的数据立刻返回，
     *  标题与列表没给的详情交给这个单线程后台任务逐条补；前端看到条目带 titlePending 就隔几秒刷新。
     *  触发点：检查 / 回填写入条目后、读动态收件箱 / 频道回填列表时（= 失败后下次进页自动重试）。 */
    private final java.util.concurrent.ExecutorService titleFixWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "follow-title-fix");
                t.setDaemon(true);
                return t;
            });
    /** 正在跑后台校正的用户（同一用户同时只跑一轮） */
    private final java.util.Set<Long> titleFixInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 上一轮因连续失败结束的用户 → 冷却截止时间：期间进页不再触发（代理没开时每次进页都白试一遍） */
    private final java.util.Map<Long, LocalDateTime> titleFixCooldown = new java.util.concurrent.ConcurrentHashMap<>();

    @Value("${VIDNOTE_YTDLP_PROXY:${vid2note.ytdlp-proxy:}}")
    private String ytdlpProxy;

    public FollowService(CreatorSubscriptionMapper subMapper, SubscriptionVideoMapper videoMapper,
                         CreatorListProbe listProbe, UserSettingMapper settingMapper,
                         SecretCrypto crypto, TaskService taskService,
                         BilibiliClient bilibiliClient,
                         YtDlpClient ytDlpClient) {
        this.subMapper = subMapper;
        this.videoMapper = videoMapper;
        this.listProbe = listProbe;
        this.settingMapper = settingMapper;
        this.crypto = crypto;
        this.taskService = taskService;
        this.bilibiliClient = bilibiliClient;
        this.ytDlpClient = ytDlpClient;
    }

    /* ==================== 关注 CRUD ==================== */

    /** 关注列表（含每个订阅的 new 计数，前端渲染角标用） */
    public List<FollowDtos.SubVO> listSubs(long userId) {
        List<CreatorSubscription> subs = subMapper.listByUser(userId);
        // 2026-12-05-8：存量订阅的头像/名称为空（早期创建时未补查）→ 列表读取时懒补一次并落库，
        // 避免用户看到「头像不展示」还以为坏了。只补空的，不覆盖用户手改过的值。
        for (CreatorSubscription s : subs) {
            boolean needName = s.getCreatorName() == null || s.getCreatorName().isBlank();
            boolean needAvatar = s.getAvatar() == null || s.getAvatar().isBlank();
            // ★2026-12-06：存量里可能存着**错误的头像**（YouTube 早期取了 thumbnails[0] = 频道横幅）。
            // 这种记录 avatar 非空、懒补不会碰它，用户就一直看到背景图。
            // 识别特征：YouTube 横幅 URL 带 `fcrop64=`（裁剪横幅），头像带 `-no-rj` 或 `=s<数字>`。
            // 命中则强制重新补一次（只针对 YouTube，B站 头像一直是对的）。
            if (!needAvatar && isWrongYoutubeAvatar(s.getPlatform(), s.getAvatar())) {
                needAvatar = true;
            }
            if (!needName && !needAvatar) continue;
            try {
                FollowDtos.ResolveCreatorVO info = resolveCreator(userId,
                        creatorHomeUrlOf(s.getPlatform(), s.getCreatorUid()));
                if (info == null) continue;
                boolean changed = false;
                if (needName && info.creatorName() != null && !info.creatorName().isBlank()) {
                    s.setCreatorName(info.creatorName());
                    changed = true;
                }
                if (needAvatar && info.avatar() != null && !info.avatar().isBlank()) {
                    s.setAvatar(info.avatar());
                    changed = true;
                }
                if (changed) subMapper.updateById(s);
            } catch (Exception e) {
                log.debug("懒补创作者信息失败（忽略）: {} {}: {}", s.getPlatform(), s.getCreatorUid(), e.getMessage());
            }
        }
        List<FollowDtos.SubVO> out = new ArrayList<>(subs.size());
        for (CreatorSubscription s : subs) {
            int newCount = Math.toIntExact(videoMapper.selectCount(
                    Wrappers.<SubscriptionVideo>lambdaQuery()
                            .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                            .eq(SubscriptionVideo::getState, SubscriptionVideo.STATE_NEW)));
            out.add(FollowDtos.SubVO.of(s, newCount));
        }
        return out;
    }

    /** 新增关注：platform + creatorUid（B站 uid / YouTube channelId 或 @handle） */
    @Transactional
    public FollowDtos.SubVO addSub(long userId, FollowDtos.AddReq req) {
        String platform = normalizePlatform(req.platform());
        String uid = req.creatorUid() == null ? "" : req.creatorUid().trim();
        if (uid.isEmpty()) {
            throw new BizException("创作者 ID 不能为空");
        }
        if (subMapper.countExisting(userId, platform, uid) > 0) {
            throw new BizException("已经关注过这个创作者了");
        }
        CreatorSubscription s = new CreatorSubscription();
        s.setUserId(userId);
        s.setPlatform(platform);
        s.setCreatorUid(uid);
        // ★2026-12-05-8：名称/头像没传时自动补查一次——否则订阅卡片只显示 UID 与首字母，
        // 用户看到的「头像不展示」正是此因（前端未带 avatar 时字段全为 NULL）。
        String name = req.creatorName();
        String avatar = req.avatar();
        if (name == null || name.isBlank() || avatar == null || avatar.isBlank()) {
            try {
                FollowDtos.ResolveCreatorVO info = resolveCreator(userId, creatorHomeUrlOf(platform, uid));
                if (info != null) {
                    if ((name == null || name.isBlank()) && info.creatorName() != null) name = info.creatorName();
                    if ((avatar == null || avatar.isBlank()) && info.avatar() != null) avatar = info.avatar();
                }
            } catch (Exception e) {
                log.warn("订阅时补查创作者信息失败（不阻断订阅）: {} {}: {}", platform, uid, e.getMessage());
            }
        }
        s.setCreatorName(name);
        s.setAvatar(avatar);
        s.setSourceUrl(req.sourceUrl() != null && !req.sourceUrl().isBlank()
                ? req.sourceUrl() : CreatorListProbe.creatorHomeUrl(platform, uid));
        s.setEnabled(1);
        s.setBaselineDone(0);
        s.setCreatedAt(LocalDateTime.now());
        subMapper.insert(s);

        // 首次关注：立刻建基线（把当前列表记成「已知」，不灌收件箱）
        try {
            baseline(s, userId);
        } catch (BizException e) {
            // 基线失败不阻断关注（例如 Cookie 还没配）：留 baselineDone=0，下次进页会重试
            log.warn("关注基线建立失败（不影响关注本身）: sub={} {}: {}", s.getId(), s.getCreatorUid(), e.getMessage());
            s.setLastResult("error: " + e.getMessage());
            s.setBackoffUntil(LocalDateTime.now().plusMinutes(BACKOFF_MIN));
            subMapper.updateById(s);
        }

        // 用户勾选了「同时回填最近 N 条」才真的灌历史。
        // ★2026-12-06：改为**异步**——回填要扫 200 条列表（yt-dlp）+ 逐条补详情（B站 每条 120ms 限频），
        // 同步执行会让「点订阅」等 5~6 秒（实测 6.2s，其中基线 1.1s、回填 5.1s）。
        // 现在订阅立刻返回（约 1s），回填在后台跑；前端不需要轮询——
        // 频道页本来就会因为 user 操作重新 load()，且回填结果落库后用户点「回填」或刷新即可见。
        // 失败只记日志（订阅本身已成功，不能让回填失败影响用户看到的订阅结果）。
        int backfill = req.backfill() == null ? 0 : Math.max(0, req.backfill());
        if (backfill > 0) {
            final long subId = s.getId();
            final int bf = backfill;
            final long ownerId = userId;
            Runnable job = () -> {
                try {
                    CreatorSubscription fresh = subMapper.selectById(subId);
                    if (fresh == null) {
                        log.warn("异步回填跳过：订阅 {} 查不到（可能已删除）", subId);
                        return;
                    }
                    backfillRecent(fresh, ownerId, bf);
                    log.info("异步回填完成: sub={} n={}", subId, bf);
                } catch (Exception e) {
                    log.warn("异步回填失败（不影响订阅）: sub={} {}", subId, e.getMessage());
                }
            };
            // ★必须等主事务提交后再跑：addSub 是 @Transactional，提交前新线程 selectById 查不到
            // 这条订阅（实测静默 return、后台回填从未执行）。用 afterCommit 钩子排到提交之后，
            // 非事务场景（测试/直接调用）则立即提交给线程池。
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager
                        .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                backfillWorker.submit(job);
                            }
                        });
            } else {
                backfillWorker.submit(job);
            }
        }
        return FollowDtos.SubVO.of(s, Math.toIntExact(videoMapper.selectCount(
                Wrappers.<SubscriptionVideo>lambdaQuery()
                        .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                        .eq(SubscriptionVideo::getState, SubscriptionVideo.STATE_NEW))));
    }

    @Transactional
    public void removeSub(long userId, long subId) {
        CreatorSubscription s = ownSub(userId, subId);
        // 先删收件箱条目（避免孤儿；任务本身已建的不动）
        videoMapper.delete(Wrappers.<SubscriptionVideo>lambdaQuery()
                .eq(SubscriptionVideo::getSubscriptionId, s.getId()));
        subMapper.deleteById(s.getId());
    }

    @Transactional
    public FollowDtos.SubVO setEnabled(long userId, long subId, boolean enabled) {
        CreatorSubscription s = ownSub(userId, subId);
        s.setEnabled(enabled ? 1 : 0);
        subMapper.updateById(s);
        return FollowDtos.SubVO.of(s, Math.toIntExact(videoMapper.selectCount(
                Wrappers.<SubscriptionVideo>lambdaQuery()
                        .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                        .eq(SubscriptionVideo::getState, SubscriptionVideo.STATE_NEW))));
    }

    /* ==================== 检查（核心：只探测） ==================== */

    /**
     * 进关注页时的批量检查：只查「冷却/退避已过」的订阅，串行、间隔由前端控制节奏（本方法一次只查一个）。
     * 返回本次检查结果（新增几条 + 状态文案），前端串行调用它。
     */
    public FollowDtos.CheckResult checkOne(long userId, long subId) {
        return checkOne(userId, subId, false);
    }

    /**
     * @param force 用户主动点「重试」时为 true：跳过退避与冷却直接重查。
     *   2026-12-06：失败后要等 30 分钟退避，若用户已修好代理/Cookie（典型场景）却点不动「检查」，
     *   只能干等——故给一个显式的强制重试入口。仅用户点击触发，进页自动检查仍走 10 分钟冷却。
     */
    public FollowDtos.CheckResult checkOne(long userId, long subId, boolean force) {
        CreatorSubscription s = ownSub(userId, subId);
        if (s.getEnabled() != null && s.getEnabled() == 0) {
            throw new BizException("该关注已停用");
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

    /**
     * 批量检查所有「冷却/退避已过」的启用订阅（2026-12-11 提速新增）。
     * 供两处共用：① 订阅页进页自动检查；② 进入工作台时的后台检查（设置开关控制，默认开）。
     *
     * 调度：B站 串行 + 1s 间隔（风控敏感，与原前端节奏一致）；YouTube 2 路并行（走代理单次很慢，
     * 串行会把整批拖到几十秒）。单个订阅失败只记在结果里，不影响其它订阅；本方法不抛异常。
     */
    public FollowDtos.CheckDueResult checkDue(long userId) {
        List<CreatorSubscription> due = subMapper.listDue(userId, COOLDOWN_MIN, MAX_CHECK_PER_PAGE);
        if (due.isEmpty()) {
            return new FollowDtos.CheckDueResult(0, 0, 0, 0, List.of());
        }
        List<FollowDtos.SubCheckVO> results = new ArrayList<>();
        List<CreatorSubscription> bili = new ArrayList<>();
        List<CreatorSubscription> yt = new ArrayList<>();
        for (CreatorSubscription s : due) {
            if (Platforms.BILIBILI.equals(s.getPlatform())) bili.add(s);
            else yt.add(s);
        }
        // B站：串行 + 间隔
        for (int i = 0; i < bili.size(); i++) {
            results.add(runDueCheck(bili.get(i), userId));
            if (i < bili.size() - 1) {
                try { Thread.sleep(CHECK_SPACE_MS); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        // YouTube：2 路并行（结果并入同一列表，顺序不影响前端展示）
        if (!yt.isEmpty()) {
            List<FollowDtos.SubCheckVO> ytOut = new ArrayList<>();
            List<java.util.concurrent.CompletableFuture<Void>> fs = new ArrayList<>();
            for (CreatorSubscription s : yt) {
                fs.add(java.util.concurrent.CompletableFuture.runAsync(
                        () -> {
                            FollowDtos.SubCheckVO vo = runDueCheck(s, userId);
                            synchronized (ytOut) { ytOut.add(vo); }
                        }, checkWorker));
            }
            try {
                java.util.concurrent.CompletableFuture.allOf(
                        fs.toArray(new java.util.concurrent.CompletableFuture[0])).join();
            } catch (Exception e) {
                log.debug("批量检查等待异常（忽略）: {}", e.getMessage());
            }
            results.addAll(ytOut);
        }
        int added = 0, removed = 0, failed = 0;
        for (FollowDtos.SubCheckVO vo : results) {
            if (vo.error() != null) failed++;
            added += vo.added() == null ? 0 : vo.added();
            removed += vo.removed() == null ? 0 : vo.removed();
        }
        return new FollowDtos.CheckDueResult(results.size(), added, removed, failed, results);
    }

    /** 批量检查中的单个订阅：跳过重复进行中的检查，异常只记录不抛出 */
    private FollowDtos.SubCheckVO runDueCheck(CreatorSubscription s, long userId) {
        long id = s.getId();
        if (!checkingInFlight.add(id)) {
            return new FollowDtos.SubCheckVO(id, s.getCreatorName(), s.getPlatform(),
                    0, 0, "skip: 正在检查中", null);
        }
        try {
            boolean initial = s.getBaselineDone() == null || s.getBaselineDone() == 0;
            FollowDtos.CheckResult r = doCheck(s, userId, initial);
            return new FollowDtos.SubCheckVO(id, s.getCreatorName(), s.getPlatform(),
                    r.added(), r.removed(), r.message(), null);
        } catch (Exception e) {
            String msg = e instanceof BizException ? e.getMessage()
                    : "检查失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            log.warn("批量检查失败（不影响其它订阅）: sub={} {}: {}", id, s.getCreatorName(), msg);
            // listRecent 失败时 doCheck 内部已回写 last_result/backoff；这里只补记非 BizException
            if (!(e instanceof BizException)) {
                try {
                    s.setLastCheckedAt(LocalDateTime.now());
                    s.setLastResult("error: " + msg);
                    s.setBackoffUntil(LocalDateTime.now().plusMinutes(BACKOFF_MIN));
                    subMapper.updateById(s);
                } catch (Exception ignored) {
                    /* 记录失败不影响返回 */
                }
            }
            return new FollowDtos.SubCheckVO(id, s.getCreatorName(), s.getPlatform(),
                    0, 0, null, msg);
        } finally {
            checkingInFlight.remove(id);
        }
    }

    /** 内部：执行一次列表 diff。initial=true 表示这是首次检查（只建基线不灌收件箱） */
    private FollowDtos.CheckResult doCheck(CreatorSubscription s, long userId, boolean initial) {
        YtDlpClient.CookieSpec cookie = cookieFor(s.getPlatform(), userId);
        String proxy = proxyFor(s.getPlatform());
        List<CreatorListProbe.ListItem> items;
        try {
            items = listProbe.listRecent(s.getPlatform(), s.getCreatorUid(), CHECK_WINDOW, cookie, proxy);
        } catch (BizException e) {
            s.setLastCheckedAt(LocalDateTime.now());
            s.setLastResult("error: " + e.getMessage());
            s.setBackoffUntil(LocalDateTime.now().plusMinutes(BACKOFF_MIN));
            subMapper.updateById(s);
            throw e; // 前端拿到真实原因（风控/需登录）直接展示
        }
        s.setLastCheckedAt(LocalDateTime.now());
        s.setBackoffUntil(null);

        if (initial) {
            // 基线：把当前列表全部记成已忽略（不进收件箱），之后只有「基线之后新增」才提示
            for (CreatorListProbe.ListItem it : items) {
                // 2026-12-05-13：基线写 baseline（不再写 skipped）——只用于 diff 去重，
                // 不该出现在「已处理」里（用户从未处理过这些）。
                insertFromList(s, it, SubscriptionVideo.STATE_BASELINE);
            }
            s.setBaselineDone(1);
            s.setLastResult("ok: 基线已建立（" + items.size() + " 条）");
            subMapper.updateById(s);
            return new FollowDtos.CheckResult(s.getId(), 0, items.size(), s.getLastResult());
        }

        Set<String> known = new HashSet<>(videoMapper.listKnownVideoIds(s.getId()));
        // #86：已在库、但封面 / 时长 / 发布时间不全的条目（存量：老代码写死 NULL、补详情又被风控拦掉）。
        // 频道列表自带这三项，检查时顺手补上——哪怕视频页一直被风控，动态里也不会是黑块封面 + 没时长。
        Set<String> incomplete = new HashSet<>(videoMapper.listIncompleteVideoIds(s.getId()));
        List<String> newlyAdded = new ArrayList<>();
        for (CreatorListProbe.ListItem it : items) {
            if (known.contains(it.videoId())) {
                if (incomplete.contains(it.videoId())) {
                    videoMapper.fillMissingFromList(s.getId(), it.videoId(), it.cover(),
                            listDuration(it), listPublished(it));
                }
                continue;
            }
            // 2026-12-05-11：新发现的视频要补详情，否则动态里认不出。
            // #86（2026-12-13）：B站 列表不带标题/封面，照旧同步补；YouTube 列表已带标题/封面/时长/发布时间，
            // 这里直接落库（原先后三项写死 NULL，补详情一旦被风控拦掉就一直是黑块封面、无时长无时间），
            // 只差「视频页原始标题」——交给后台任务，不拖慢检查。
            int n = insertFromList(s, it, SubscriptionVideo.STATE_NEW);
            if (n > 0) newlyAdded.add(it.videoId());
        }
        enrichAfterInsert(s, userId, newlyAdded);
        int added = newlyAdded.size();
        // 2026-12-06 用户需求「已处理的动态里有些被删掉了，这里的记录也应该删掉」：
        // 检查时校验「已处理」（skipped/queued）条目是否已失效。2026-12-11 提速后：
        // 任务被删的本地判定每次都做；平台侧存在性探测按 6 小时节流（见 pruneDeleted）。
        // 放在新增之后、返回值之前：拿不到准确结果时只记日志，绝不影响检查本身。
        int removed = pruneDeleted(s, userId);
        String msg = added > 0 ? "ok: 发现 " + added + " 个新视频" : "ok: 暂无更新";
        if (removed > 0) msg += "，清理 " + removed + " 条已失效视频";
        s.setLastResult(msg);
        subMapper.updateById(s);
        return new FollowDtos.CheckResult(s.getId(), added, items.size(), s.getLastResult(), removed);
    }

    /**
     * 清理「已失效」的已处理条目（2026-12-06 用户需求「已处理的动态，有些被删掉了，这里的记录也应该也删掉」）。
     *
     * ★实测发现用户说的「被删掉」其实有两种，都要处理（6 条已处理里 5 条属于第二种）：
     *  ① **平台侧视频被删**：B站 view 接口 code=-404、YouTube oEmbed 400/404；
     *  ② **工作台里任务被删**（更常见）：video_task 里已查不到该 task_id。
     *     这种记录最坑——「打开」按钮点了会进 404 播放器页。
     *
     * 为什么只查 skipped/queued：
     *  · new 还挂在收件箱顶部、用户马上要处理，删了反而让人困惑；
     *  · backlog 属于频道页历史、baseline 只用于去重，都不在「已处理」语义内。
     *
     * 判定为什么这么保守（宁可不删）：
     *  · B站 view 对已删视频返回 -404，但风控 412/403、网络失败同样会走异常分支——这些**不是删除**；
     *  · YouTube oEmbed 走平台代理，代理没开时整批失败 → 跳过；
     *  · 任务查询走本地库，异常同样跳过。
     *
     * 性能（2026-12-11 提速）：原实现每轮检查都对全部已处理条目逐条打平台接口，
     * 已处理几十条的订阅单次检查被拖到几十秒、且 10 分钟冷却一过又全量重跑。
     * 现在拆成两层：
     *  · **任务已被删除**=本地库判定，零网络成本，每次检查都做（实测占「失效」的绝大多数）；
     *  · **平台侧视频被删**=网络探测，按 PRUNE_INTERVAL_HOURS 节流 + 单轮上限，
     *    即使探测部分失败也记时间，避免代理/Cookie 故障时每 10 分钟重试风暴。
     * @return 实际删掉的条数
     */
    private int pruneDeleted(CreatorSubscription s, long userId) {
        List<SubscriptionVideo> handled;
        try {
            handled = videoMapper.listHandled(s.getId());
        } catch (Exception e) {
            log.debug("读取已处理条目失败（跳过清理）: sub={} {}", s.getId(), e.getMessage());
            return 0;
        }
        if (handled.isEmpty()) return 0;
        // 平台侧探测是否到期（本地任务删除判定不受此限）
        boolean platformDue = s.getLastPrunedAt() == null
                || s.getLastPrunedAt().isBefore(LocalDateTime.now().minusHours(PRUNE_INTERVAL_HOURS));
        boolean biliProbe = platformDue && Platforms.BILIBILI.equals(s.getPlatform());
        // YouTube oEmbed 必须走代理；未配置代理时每次尝试都要等超时，直接跳过（代理配好后下一轮再查）
        boolean ytProbe = platformDue && Platforms.YOUTUBE.equals(s.getPlatform()) && !ytdlpProxy.isBlank();
        // 平台探测候选（2026-12-11 游标轮转）：按 id 升序、从 last_pruned_id 之后取，单轮最多 30 条；
        // 走到末尾后下一轮归零从头发起，保证「已处理条目很多」时分多轮全部覆盖，而不是每轮只查最新 30 条。
        Set<Long> probeIds = new HashSet<>();
        long nextCursor = s.getLastPrunedId() == null ? 0L : s.getLastPrunedId();
        if (biliProbe || ytProbe) {
            List<SubscriptionVideo> ordered = new ArrayList<>(handled);
            ordered.sort(java.util.Comparator.comparing(SubscriptionVideo::getId));
            List<SubscriptionVideo> remaining = new ArrayList<>();
            for (SubscriptionVideo v : ordered) {
                if (v.getId() != null && v.getId() > nextCursor) remaining.add(v);
            }
            // 游标已在末尾（或首次为 0）→ 从头开始；本轮取满则记录新游标，未取满说明到底了、下轮归零
            List<SubscriptionVideo> round = remaining.isEmpty() ? ordered : remaining;
            List<SubscriptionVideo> chosen = round.subList(0, Math.min(round.size(), PRUNE_PLATFORM_MAX));
            for (SubscriptionVideo v : chosen) probeIds.add(v.getId());
            nextCursor = chosen.size() >= PRUNE_PLATFORM_MAX && !chosen.isEmpty()
                    ? chosen.get(chosen.size() - 1).getId() : 0L;
        }
        int removed = 0;
        try {
            String cookie = biliProbe ? rawCookie(userId, Platforms.BILIBILI) : null;
            for (SubscriptionVideo v : handled) {
                // ② 任务已被删除（工作台删任务）：本地库判定，最快也最常见，先查
                if (v.getTaskId() != null && taskService.isDeleted(v.getTaskId())) {
                    if (videoMapper.deleteById(v.getId()) > 0) {
                        removed++;
                        log.info("清理任务已删除的订阅记录: sub={} video={} taskId={} title={}",
                                s.getId(), v.getVideoId(), v.getTaskId(), v.getTitle());
                    }
                    continue;
                }
                // ① 平台侧视频被删：仅节流到期时探测，且只探本轮游标圈定的条目
                if (!probeIds.contains(v.getId())) continue;
                boolean gone = false;
                if (biliProbe) {
                    gone = bilibiliClient.isVideoGone(v.getVideoId(), cookie);
                } else {
                    gone = isYoutubeVideoGone(v.getVideoId());
                }
                if (gone && videoMapper.deleteById(v.getId()) > 0) {
                    removed++;
                    log.info("清理平台已删除的订阅视频: sub={} video={} state={} title={}",
                            s.getId(), v.getVideoId(), v.getState(), v.getTitle());
                }
                // B站 view 接口限频：与 enrichDetails 同口径逐条间隔 120ms
                if (biliProbe) {
                    try { Thread.sleep(120); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
            }
            if (biliProbe || ytProbe) {
                // 即使部分探测失败也记时间：避免故障期间每 10 分钟重试风暴；游标推进保证下一轮换一批
                s.setLastPrunedAt(LocalDateTime.now());
                s.setLastPrunedId(nextCursor);
            }
        } catch (Exception e) {
            // 清理是尽力而为：中途失败不影响已删的部分，也不影响检查结果
            log.debug("清理已失效条目时中断: sub={} {}", s.getId(), e.getMessage());
        }
        return removed;
    }

    /**
     * YouTube 视频是否存在：用 oEmbed 端点（无需 API Key，200=存在，400/404=不存在或私有）。
     * 走与 yt-dlp 同款代理（国内直连不通，实测直连全部 000）。
     * 网络/代理失败一律返回 false（=不删），避免把「代理没开」误判成「视频被删」。
     */
    private boolean isYoutubeVideoGone(String videoId) {
        String url = "https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=" + videoId;
        java.net.HttpURLConnection conn = null;
        try {
            java.net.Proxy proxy = java.net.Proxy.NO_PROXY;
            if (ytdlpProxy != null && !ytdlpProxy.isBlank()) {
                java.net.URI p = java.net.URI.create(ytdlpProxy.trim());
                proxy = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress(p.getHost(), p.getPort()));
            }
            conn = (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection(proxy);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(10_000);
            int code = conn.getResponseCode();
            // 200=存在；404=已删除/私有；400=oEmbed 不认这个 id（同样是失效）
            // 5xx/429/网络异常等 → 无法判定，返回 false 不删
            return code == 404 || code == 400;
        } catch (Exception e) {
            log.debug("YouTube 存在性判定失败（{}，按仍存在处理）：{}", videoId, e.getMessage());
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 回填最近 N 条（用户主动）：先做归属校验再调用内部实现 */
    @Transactional
    public FollowDtos.CheckResult backfillForUser(long userId, long subId, int n) {
        CreatorSubscription s = ownSub(userId, subId);
        return backfillRecent(s, userId, Math.min(Math.max(n, 1), BACKFILL_MAX));
    }

    /** 回填最近 N 条（用户主动要历史时才做）：把最近 N 条里「已知集合之外」的补进收件箱。
     *
     *  ★2026-12-06 修复「回填无法生效」：原来这里直接用请求的 n 去拉列表，而**基线**用的
     *  是 CHECK_WINDOW=20 —— 用户默认回填 10（设置里「关注回填条数」默认值），10 < 20，
     *  于是回填扫到的这 10 条必然全部已在基线里 → added 恒为 0，界面表现就是「点了没反应」。
     *
     *  修法：实际拉取深度至少覆盖基线窗口（`max(n, BASELINE_WINDOW + n)`，封顶 BACKFILL_MAX
     *  对应的两次基线深度），保证能摸到基线之外的历史；`insertIgnore` 本身幂等，
     *  多扫的部分会自动被 known 集合过滤掉，不会误加。 */
    @Transactional
    public FollowDtos.CheckResult backfillRecent(CreatorSubscription s, long userId, int n) {
        YtDlpClient.CookieSpec cookie = cookieFor(s.getPlatform(), userId);
        String proxy = proxyFor(s.getPlatform());
        int want = Math.max(n, 1);
        // 已有记录（videoId -> state）：既用于判断「漏」（未收录 / 仍为 baseline），
        // 也用于决定扫描深度（已收录越多，说明回填推进得越深，需要扫得更远）。
        Map<String, String> existing = new HashMap<>();
        for (SubscriptionVideo row : videoMapper.selectList(Wrappers.<SubscriptionVideo>lambdaQuery()
                .eq(SubscriptionVideo::getSubscriptionId, s.getId()))) {
            existing.put(row.getVideoId(), row.getState());
        }
        // ★2026-12-06 用户实测纠正：yt-dlp 的 B站 space 列表**没有 200 条上限**，
        // 请求多少给多少（实测 513707194 请求 500 → 返回 500；16301923 请求 1000 → 返回 867），
        // 且本身就是「最新在前」的时间倒序。
        // ★2026-12-15 用户反馈优化：原实现只圈列表最前面 want 条——第一次回填后这 N 条必然都已收录，
        // 第二次点回填只会提示「无需重复回填」，更早的历史永远摸不到（扫描深度 200 白拉）。
        // 现在改为「沿列表自新到老补漏，凑满 want 条新增/提级才停」：
        //  · 每次点击都从**点击时的最新一条**开始（用户口径），最新 N 条里的缺口照常补；
        //  · 已收录的条目跳过、不占名额 → 下一次点击自然继续往更早的历史推进；
        //  · 扫描深度随已收录数量增长（至少 BACKFILL_SCAN、封顶 BACKFILL_SCAN_MAX），
        //    老订阅多点几次也能摸到基线之外更深的历史。
        int scan = Math.min(Math.max(BACKFILL_SCAN, existing.size() + want + CHECK_WINDOW),
                BACKFILL_SCAN_MAX);
        List<CreatorListProbe.ListItem> items;
        try {
            items = listProbe.listRecent(s.getPlatform(), s.getCreatorUid(), scan, cookie, proxy);
        } catch (BizException e) {
            throw new BizException("回填失败：" + e.getMessage());
        }
        List<String> newlyAdded = new ArrayList<>();
        for (CreatorListProbe.ListItem it : items) {
            if (newlyAdded.size() >= want) break; // 凑满本次要补的条数
            String prevState = existing.get(it.videoId());
            // 2026-12-06：flat 列表里能拿到的时长/发布时间直接存（YouTube 的 flat 自带 duration；
            // B站 两者都没有，留给 enrichDetails 逐条补）。
            BigDecimal dur = listDuration(it);
            LocalDateTime pub = listPublished(it);
            if (prevState != null) {
                // 已存在：baseline（订阅时的静默基线）提级为 backlog → 用户终于能在回填列表里看到它；
                // backlog/queued/new/skipped 保持原状态（不重复、不回退、不占本次名额）
                if (SubscriptionVideo.STATE_BASELINE.equals(prevState)) {
                    videoMapper.promoteToBacklog(s.getId(), it.videoId());
                    // #86：老基线建于「检查路径不存列表字段」的时期，封面/时长/发布时间全空——提级时用列表自带的补上
                    videoMapper.fillMissingFromList(s.getId(), it.videoId(), it.cover(), dur, pub);
                    newlyAdded.add(it.videoId());
                }
                continue;
            }
            // 2026-12-05-13 用户口径：回填的视频进「频道页」而不是「动态/已处理」
            // 2026-12-06：flat 自带的封面也一并存（YouTube 有；B站 无则由 enrichDetails 补）
            int c = insertFromList(s, it, SubscriptionVideo.STATE_BACKLOG);
            if (c > 0) newlyAdded.add(it.videoId());
        }
        // ★2026-12-05-11：flat 列表不返回标题/封面/时长（B站尤其），新增条目必须补详情，
        // 否则动态列表全是「(暂无标题)」+ 黑块，用户根本分不清要生成哪个视频。
        int enriched = enrichAfterInsert(s, userId, newlyAdded);
        // 提示文案：0 新增=扫描窗口内没有可补的（不一定代表整个创作者只有这么多视频）；
        // 不足 N 条且已到底=列表末尾；不足 N 条但没到底=窗口已补完，可再点一次继续往前。
        String msg;
        int listedTotal = items.size();
        boolean reachedEnd = listedTotal < scan; // 列表比扫描深度短 = 已经到底
        if (newlyAdded.isEmpty()) {
            msg = "回填完成：最近 " + listedTotal + " 条视频都已在回填列表中，无需重复回填";
            if (reachedEnd) {
                msg = "回填完成：该创作者可获取的 " + listedTotal + " 条视频都已回填，无需重复回填";
            }
        } else {
            msg = "回填完成，新增 " + newlyAdded.size() + " 条"
                + (enriched < newlyAdded.size() ? "（" + enriched + " 条已补全标题）" : "");
            if (newlyAdded.size() < want && reachedEnd) {
                msg += "——该创作者可获取的视频只有 " + listedTotal + " 条，已到列表末尾";
            } else if (newlyAdded.size() < want) {
                msg += "（本次扫描最近 " + listedTotal + " 条，可再点一次继续往前回填）";
            }
        }
        return new FollowDtos.CheckResult(s.getId(), newlyAdded.size(), items.size(), msg);
    }

    /**
     * 给一批收件箱条目补「标题/封面/时长/发布时间」（2026-12-05-11）。
     * flat 列表只给视频 ID，这里按平台逐条查详情并回写——只在「新增」时调用，
     * 数量可控（回填 N 条就查 N 次），不做全量扫描。
     * 尽力而为：单条失败跳过，不阻断整体流程。
     * #86（2026-12-13）起这里只管 B站 新增条目、标题为空的懒补和 enrichMissing 接口；
     * YouTube 新增条目的原始标题走后台任务（见 kickTitleFix），不在这里同步探测。
     */
    private int enrichDetails(CreatorSubscription s, long userId, List<String> videoIds) {
        if (videoIds == null || videoIds.isEmpty()) return 0;
        int ok = 0;
        if (Platforms.BILIBILI.equals(s.getPlatform())) {
            String cookie = rawCookie(userId, Platforms.BILIBILI);
            for (String vid : videoIds) {
                BilibiliClient.BiliMeta m = bilibiliClient.detailsByBvid(vid, cookie);
                if (m == null || m.title() == null) continue;
                int n = videoMapper.updateDetails(s.getId(), vid, m.title(), m.cover(),
                        m.duration() == null ? null : java.math.BigDecimal.valueOf(m.duration()),
                        m.publishEpoch() == null ? null
                                : LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(m.publishEpoch()),
                                        java.time.ZoneId.systemDefault()));
                if (n > 0) ok++;
                // 限频：B站 view 接口连续调用易触发风控，逐条之间歇 120ms
                try { Thread.sleep(120); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        } else {
            // YouTube（#86，2026-12-13 改口径）：标题以视频页为准——频道列表给的可能是 UP 主另配的英文版、
            // 且长标题被截到 100 字符。只要还没按视频页校正过（title_verified=0）就访问一次视频页：
            // 标题换成原始标题，列表没给的封面/时长/发布时间一并补上（verifyYoutubeTitle）；
            // 已校正过的条目不再访问视频页。
            // （历史：2026-12-06 之前这里是「标题已存在就 continue」，而 YouTube 列表自带标题，
            //   于是时长 / 发布时间从不补；2026-12-06 改成「任一缺失才补」。）
            for (String vid : videoIds) {
                SubscriptionVideo row = videoMapper.selectOne(Wrappers.<SubscriptionVideo>lambdaQuery()
                        .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                        .eq(SubscriptionVideo::getVideoId, vid));
                if (row == null) continue;
                if (isTitleVerified(row)) { ok++; continue; }
                if (!verifyYoutubeTitle(userId, row)) continue;
                SubscriptionVideo fresh = videoMapper.selectById(row.getId());
                if (fresh == null) continue;
                row.setTitle(fresh.getTitle());
                row.setCover(fresh.getCover());
                row.setDuration(fresh.getDuration());
                row.setPublishedAt(fresh.getPublishedAt());
                row.setTitleVerified(fresh.getTitleVerified());
                ok++;
            }
        }
        return ok;
    }

    /* ==================== #86 YouTube 标题以视频页为准（2026-12-13） ==================== */

    /** 列表自带的时长（秒）→ 库里的 BigDecimal；列表没给则 null */
    private static BigDecimal listDuration(CreatorListProbe.ListItem it) {
        return it.duration() == null ? null : BigDecimal.valueOf(it.duration());
    }

    /** 列表自带的发布时间（epoch 秒）→ 库里的 LocalDateTime；列表没给则 null */
    private static LocalDateTime listPublished(CreatorListProbe.ListItem it) {
        return it.publishEpoch() == null ? null
                : LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(it.publishEpoch()),
                        java.time.ZoneId.systemDefault());
    }

    /** 列表条目落库：标题 + 列表自带的时长 / 封面 / 发布时间（B站 列表不带这三项，留空由 enrichDetails 补） */
    private int insertFromList(CreatorSubscription s, CreatorListProbe.ListItem it, String state) {
        return videoMapper.insertIgnore(s.getId(), it.videoId(), it.url(), it.title(),
                listDuration(it), it.cover(), listPublished(it), state);
    }

    /** 新增 / 提级出来的条目的补详情入口。
     *  B站：列表不带标题 / 封面 → 照旧同步补（view 接口快，还要逐条限频）。
     *  YouTube：列表已带标题 / 封面 / 时长 / 发布时间，只差「视频页原始标题」→ 交给后台任务，
     *  不拖慢本次操作（视频页探测走代理单条十几秒）。每次走到这里都触发一次：没有新条目时
     *  相当于给之前失败的条目一次重试机会。
     *  @return 标题已就绪的条数（YouTube=列表已给标题的条数；原始标题随后台任务到位） */
    private int enrichAfterInsert(CreatorSubscription s, long userId, List<String> newlyAdded) {
        if (Platforms.BILIBILI.equals(s.getPlatform())) {
            return enrichDetails(s, userId, newlyAdded);
        }
        kickTitleFix(userId);
        if (newlyAdded.isEmpty()) return 0;
        return Math.toIntExact(videoMapper.selectCount(Wrappers.<SubscriptionVideo>lambdaQuery()
                .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                .in(SubscriptionVideo::getVideoId, newlyAdded)
                .isNotNull(SubscriptionVideo::getTitle)
                .ne(SubscriptionVideo::getTitle, "")));
    }

    private static boolean isTitleVerified(SubscriptionVideo row) {
        return row.getTitleVerified() != null && row.getTitleVerified() == 1;
    }

    /** 触发 YouTube 标题后台校正：没有待校正条目 / 已有任务在跑 / 冷却中时什么都不做，可以放心反复调。
     *  在事务里调用时排到提交之后——刚插入的条目提交前后台线程查不到。 */
    private void kickTitleFix(long userId) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                && org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            submitTitleFix(userId);
                        }
                    });
            return;
        }
        submitTitleFix(userId);
    }

    private void submitTitleFix(long userId) {
        if (!titleFixInFlight.add(userId)) return; // 已有一轮在跑
        boolean submitted = false;
        try {
            LocalDateTime until = titleFixCooldown.get(userId);
            if (until != null) {
                if (until.isAfter(LocalDateTime.now())) return;
                titleFixCooldown.remove(userId);
            }
            if (videoMapper.listPendingTitleFix(userId, 1, TITLE_FIX_RETRY_MIN).isEmpty()) return;
            titleFixWorker.submit(() -> runTitleFix(userId));
            submitted = true;
        } catch (Exception e) {
            log.debug("触发 YouTube 标题后台校正失败（忽略）: user={} {}", userId, e.getMessage());
        } finally {
            if (!submitted) titleFixInFlight.remove(userId);
        }
    }

    /** 后台校正一轮：分批取待校正条目、逐条访问视频页，直到取完；
     *  连续失败达上限就提前结束并进入冷却（代理没开 / 被风控时别一直打）。 */
    private void runTitleFix(long userId) {
        int done = 0;
        boolean aborted = false;
        try {
            while (true) {
                List<SubscriptionVideo> batch =
                        videoMapper.listPendingTitleFix(userId, TITLE_FIX_BATCH, TITLE_FIX_RETRY_MIN);
                if (batch.isEmpty()) break;
                int failStreak = 0;
                for (SubscriptionVideo v : batch) {
                    if (verifyYoutubeTitle(userId, v)) {
                        failStreak = 0;
                        done++;
                    } else if (++failStreak >= TITLE_FIX_FAIL_STOP) {
                        aborted = true;
                        break;
                    }
                }
                if (aborted) break;
            }
            if (done > 0) log.info("YouTube 标题后台校正完成: user={} 校正 {} 条", userId, done);
            if (aborted) log.info("YouTube 标题后台校正本轮提前结束（连续失败）: user={} 已校正 {} 条", userId, done);
        } catch (Exception e) {
            log.warn("YouTube 标题后台校正中断: user={} {}", userId, e.getMessage());
        } finally {
            if (aborted) titleFixCooldown.put(userId, LocalDateTime.now().plusMinutes(TITLE_FIX_COOLDOWN_MIN));
            titleFixInFlight.remove(userId);
        }
    }

    /** 访问视频页取原始标题并回写。
     *  @return true=这条处理完了（校正成功，或条目 / 订阅已不存在）；false=这次没成功（已记尝试时间，稍后再轮到） */
    private boolean verifyYoutubeTitle(long userId, SubscriptionVideo row) {
        CreatorSubscription s = subMapper.selectById(row.getSubscriptionId());
        if (s == null) return true;
        // ★2026-12-13 实测：yt-dlp 的 -J 视频页探测经常被 YouTube 风控拦（「风控拦截，改用 android 客户端重试」
        // 后仍失败，连续两条就把一轮打停），而 **oEmbed 端点稳定得多、还直接返回原始标题**
        // （实测 orlD09V8O1w → 「2027 海外联盟营销怎么赚钱？…」，正是用户在 YouTube 中文界面看到的那版）。
        // 所以先走 oEmbed（轻量 JSON、无 yt-dlp、风控豁免度高）；拿不到再退回 yt-dlp 探测（顺带拿精确发布时间）。
        OembedMeta oe = oembedYoutube(row.getVideoId());
        if (oe != null && oe.title() != null && !oe.title().isBlank()) {
            videoMapper.applyVerifiedTitle(s.getId(), row.getVideoId(), clip(oe.title(), 512),
                    oe.thumbnail() == null ? null : clip(oe.thumbnail(), 1024), null, null);
            return true;
        }
        YtDlpClient.ProbeResult pr = null;
        try {
            pr = ytDlpClient.probe("https://www.youtube.com/watch?v=" + row.getVideoId(),
                    cookieSpec(userId, Platforms.YOUTUBE), null, ytdlpProxy);
        } catch (Exception e) {
            log.debug("YouTube 视频页探测失败（{}）：{}", row.getVideoId(), e.getMessage());
        }
        if (pr == null || pr.title() == null || pr.title().isBlank()) {
            videoMapper.markTitleTried(s.getId(), row.getVideoId());
            return false;
        }
        // ★单位注意：YtDlpClient.probe() 的 publishEpoch 取自 yt-dlp 的 timestamp 字段，是 **秒**
        //（B站 detailsByBvid 内部已 *1000 转毫秒，两者不同），这里必须用 ofEpochSecond。
        // 封面 / 时长为空或 0 时传 null：SQL 里是 COALESCE(新值, 旧值)，传空串或 0 会把列表已有的好值盖掉。
        videoMapper.applyVerifiedTitle(s.getId(), row.getVideoId(), clip(pr.title(), 512),
                pr.thumbnail() == null || pr.thumbnail().isBlank() ? null : clip(pr.thumbnail(), 1024),
                pr.duration() == null || pr.duration() <= 0 ? null : BigDecimal.valueOf(pr.duration()),
                pr.publishEpoch() == null ? null
                        : LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(pr.publishEpoch()),
                                java.time.ZoneId.systemDefault()));
        return true;
    }

    /** 落库前按列宽截断（title varchar(512) / cover varchar(1024)）：oEmbed 的标题长度不受我们控制 */
    private static String clip(String s, int max) {
        if (s == null) return null;
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    /** YouTube oEmbed 结果（title + 缩略图）：端点无需 Key，200=存在 */
    record OembedMeta(String title, String thumbnail) {
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper OM =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * YouTube oEmbed（2026-12-13 #86 后台校正的首选途径）：一个轻量 JSON，返回视频的**原始标题**
     * （不是频道列表那种按观众语言本地化的版本），还带 thumbnail_url。404/400=视频不存在或私有。
     * 走与 yt-dlp 同款代理（国内直连不通）；网络/代理失败返回 null（交给调用方退回 yt-dlp / 下次重试）。
     */
    OembedMeta oembedYoutube(String videoId) {
        String url = "https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=" + videoId;
        java.net.HttpURLConnection conn = null;
        try {
            java.net.Proxy proxy = java.net.Proxy.NO_PROXY;
            if (ytdlpProxy != null && !ytdlpProxy.isBlank()) {
                java.net.URI p = java.net.URI.create(ytdlpProxy.trim());
                proxy = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress(p.getHost(), p.getPort()));
            }
            conn = (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection(proxy);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(10_000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                log.debug("YouTube oEmbed 非 200（{}）：{}", videoId, code);
                return null;
            }
            try (java.io.InputStream in = conn.getInputStream()) {
                com.fasterxml.jackson.databind.JsonNode j = OM.readTree(in);
                String title = j.path("title").asText(null);
                if (title == null || title.isBlank()) return null;
                String thumb = j.path("thumbnail_url").asText(null);
                return new OembedMeta(title.trim(), thumb == null || thumb.isBlank() ? null : thumb.trim());
            }
        } catch (Exception e) {
            log.debug("YouTube oEmbed 失败（{}，按未取到处理）：{}", videoId, e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 存量补全：给某订阅下「缺时长或发布时间」的条目补详情（2026-12-06）。
     *
     * 背景：此前 YouTube 的 enrichDetails 看到 title 已存在就直接 continue，
     * 从不补 duration/published_at → 历史 YouTube 回填条目这两个字段恒为 NULL
     * （用户反馈「B站有，YouTube 没有」）。B站 侧则是因为旧数据在补全逻辑上线前就入库。
     *
     * 走现有的 enrichDetails（内部按平台分派；B站 逐条 120ms 限频）。
     * YouTube 条目只要没按视频页校正过标题就会访问一次视频页（单条十几秒）——所以 limit 别给大；
     * 日常不必手动调它：读动态 / 频道页时后台任务会自动补（#86）。
     * 注意：YouTube 的「时长」现在由 flat 列表直接带出（见 CreatorListProbe.ListItem），
     * 但**存量**条目已经入库、不会再走列表，所以这里对 YouTube 用 yt-dlp 逐条补（较慢，用户主动触发）。
     *
     * @param limit 单次最多补多少条（默认 20，避免一次性打太多请求）
     * @return 实际补全成功的条数
     */
    public int enrichMissing(long userId, long subId, int limit) {
        CreatorSubscription s = ownSub(userId, subId);
        int cap = Math.min(Math.max(limit, 1), 50);
        List<String> ids = videoMapper.listMissingDetails(subId, cap);
        if (ids.isEmpty()) return 0;
        return enrichDetails(s, userId, ids);
    }

    /* ==================== 收件箱操作 ==================== */

    /**
     * 动态收件箱（2026-12-06 用户口径改版）：
     *  · new     全量返回
     *  · skipped 只返回最近 skipDays 天（用户反馈「已忽略的数量也会随着使用而增加」，长期会越滚越长）
     *  · queued  **不返回**（用户原话「生成了的视频不需要在已处理中显示」——任务已在工作台/频道页可见）
     *
     * ★为什么不做「删掉旧记录」：subscription_video 同时承担**去重**职责
     *   （doCheck 用 listKnownVideoIds 判「这个视频见过没」），删掉已忽略记录会让
     *   用户刚忽略的视频下次检查又变成「新视频」弹出来。所以记录全留，只收敛**展示窗口**。
     *
     * @return items + olderSkipped（窗口外已收起的已忽略条数，供前端提示）
     */
    public FollowDtos.InboxVO listInbox(long userId, int limit) {
        return listInbox(userId, limit, SKIP_VISIBLE_DAYS);
    }

    public FollowDtos.InboxVO listInbox(long userId, int limit, int skipDays) {
        // #86：有待校正标题的 YouTube 条目 → 后台任务补（已有任务在跑 / 冷却中时什么都不做）。
        // 放在读取路径上 = 上次失败后下次进页自动重试，前端不用额外调用。
        kickTitleFix(userId);
        int days = Math.max(skipDays, 1);
        List<SubscriptionVideo> list = videoMapper.listForInbox(userId, Math.min(Math.max(limit, 1), 300), days, false);
        // ★2026-12-05-11：存量条目（此修复前回填的）标题为空 → 进来时懒补一次并落库，
        // 避免用户一直看到「(暂无标题)」。只补 title 为空的，且每订阅最多补 12 条（限频防封）。
        lazyEnrichMissingTitles(userId, list);
        // ★2026-12-06 用户需求「已处理的动态里被删掉的记录也应该删掉」：
        // 这里是「任务已被工作台删除」的即时过滤——纯本地库判定（selectById），零网络开销，
        // 所以放在读取路径上做，不受检查的 10 分钟冷却影响：用户删完任务回到订阅页立刻生效。
        // 平台侧视频被删的判定要打网络（有成本），放在 doCheck 里随检查一起做（见 pruneDeleted）。
        List<SubscriptionVideo> rows = new ArrayList<>(list.size());
        List<Long> staleIds = new ArrayList<>();
        for (SubscriptionVideo v : list) {
            if (v.getTaskId() != null && taskService.isDeleted(v.getTaskId())) {
                staleIds.add(v.getId());
                continue;
            }
            rows.add(v);
        }
        if (!staleIds.isEmpty()) {
            try {
                videoMapper.delete(Wrappers.<SubscriptionVideo>lambdaQuery()
                        .in(SubscriptionVideo::getId, staleIds));
                log.info("收件箱即时清理任务已删除的记录 {} 条: {}", staleIds.size(), staleIds);
            } catch (Exception e) {
                // 清理失败不影响列表返回（下次读取会再试）
                log.debug("收件箱清理失效记录失败: {}", e.getMessage());
            }
        }
        List<FollowDtos.VideoVO> out = new ArrayList<>(rows.size());
        for (SubscriptionVideo v : rows) {
            CreatorSubscription s = subMapper.selectById(v.getSubscriptionId());
            out.add(FollowDtos.VideoVO.of(v, s));
        }
        // 窗口外已收起的已忽略条数（提示「更早的 N 条已收起」，记录仍在库里用于去重）
        long older = 0;
        try {
            older = videoMapper.countSkippedOlderThan(userId, days);
        } catch (Exception e) {
            log.debug("统计已收起的已忽略条数失败（不影响列表）: {}", e.getMessage());
        }
        return new FollowDtos.InboxVO(out, Math.toIntExact(older), days);
    }

    /**
     * 懒补存量条目的标题/封面（2026-12-05-11）：只在读取收件箱时触发，
     * 每个订阅最多补 12 条、B站逐条限频——避免一次性打爆平台接口。
     */
    private void lazyEnrichMissingTitles(long userId, List<SubscriptionVideo> list) {
        java.util.Map<Long, Integer> budget = new java.util.HashMap<>();
        for (SubscriptionVideo v : list) {
            if (v.getTitle() != null && !v.getTitle().isBlank()) continue;
            long subId = v.getSubscriptionId();
            int used = budget.getOrDefault(subId, 0);
            if (used >= 12) continue;
            CreatorSubscription s = subMapper.selectById(subId);
            if (s == null) continue;
            budget.put(subId, used + 1);
            enrichDetails(s, userId, List.of(v.getVideoId()));
            // 回读补全后的值给本次响应
            SubscriptionVideo fresh = videoMapper.selectById(v.getId());
            if (fresh != null) {
                v.setTitle(fresh.getTitle());
                v.setCover(fresh.getCover());
                v.setDuration(fresh.getDuration());
                v.setPublishedAt(fresh.getPublishedAt());
            }
        }
    }

    /**
     * 某订阅的回填历史（2026-12-05-13 频道页展示用）：用户点「回填」拉取的老投稿。
     * 与动态收件箱（new/skipped）分开，避免把历史视频混进「已处理」。
     */
    public List<FollowDtos.VideoVO> listBacklog(long userId, long subId, int limit) {
        CreatorSubscription s = ownSub(userId, subId);
        // #86：频道页的回填条目同样可能待校正标题（存量 + 刚回填的），读的时候触发后台任务
        kickTitleFix(userId);
        List<SubscriptionVideo> list = videoMapper.listBacklog(s.getId(), Math.min(Math.max(limit, 1), 300));
        lazyEnrichMissingTitles(userId, list);
        List<FollowDtos.VideoVO> out = new ArrayList<>(list.size());
        for (SubscriptionVideo v : list) {
            out.add(FollowDtos.VideoVO.of(v, s));
        }
        return out;
    }

    /** 未读角标（顶栏）：全部 new 的条数 */
    public int newCount(long userId) {
        return subMapper.countNewByUser(userId);
    }

    /** 忽略一条（new → skipped）；也支持撤销（skipped → new） */
    @Transactional
    public void setVideoState(long userId, long videoId, String state) {
        SubscriptionVideo v = ownVideo(userId, videoId);
        if (!SubscriptionVideo.STATE_NEW.equals(state) && !SubscriptionVideo.STATE_SKIPPED.equals(state)) {
            throw new BizException("不支持的状态：" + state);
        }
        videoMapper.markState(v.getId(), state);
    }

    /** 用这一条创建任务（用户明确点了「生成」才走这里）；返回任务 id 供前端跳转。
     *
     * @param templateId 总结模板（2026-12-08 用户需求）：null/0=默认五段；-2=内容总结；-1=灵活总结；>0=自定义。
     *                   由前端「生成时选模板」弹窗传入（设置→常规开关控制要不要弹）；不传=默认五段。
     *                   校验与解析复用 SummaryTemplateService（已删/他人的模板会抛错）。
     */
    @Transactional
    public long createTaskFromVideo(long userId, LoginUser user, long videoId) {
        return createTaskFromVideo(userId, user, videoId, null);
    }

    @Transactional
    public long createTaskFromVideo(long userId, LoginUser user, long videoId, Long templateId) {
        SubscriptionVideo v = ownVideo(userId, videoId);
        if (SubscriptionVideo.STATE_QUEUED.equals(v.getState()) && v.getTaskId() != null) {
            return v.getTaskId(); // 已建过：幂等返回
        }
        if (v.getVideoUrl() == null || v.getVideoUrl().isBlank()) {
            throw new BizException("该条目缺少视频链接，无法创建任务");
        }
        // 复用现有建任务链路（下载/转写/总结全套），子语言不指定
        var vo = taskService.createLinkTask(user, v.getVideoUrl(), templateId, null, null);
        videoMapper.markQueued(v.getId(), vo.id());
        return vo.id();
    }

    /* ==================== 内部工具 ==================== */

    private CreatorSubscription ownSub(long userId, long subId) {
        CreatorSubscription s = subMapper.selectById(subId);
        if (s == null || s.getUserId() == null || s.getUserId() != userId) {
            throw new BizException("关注不存在");
        }
        return s;
    }

    private SubscriptionVideo ownVideo(long userId, long videoId) {
        SubscriptionVideo v = videoMapper.selectById(videoId);
        if (v == null) {
            throw new BizException("视频不存在");
        }
        CreatorSubscription s = subMapper.selectById(v.getSubscriptionId());
        if (s == null || s.getUserId() == null || s.getUserId() != userId) {
            throw new BizException("无权操作该视频");
        }
        return v;
    }

    /** B站必需 Cookie（匿名必被风控）；YouTube 有就带、没有也能用 */
    private YtDlpClient.CookieSpec cookieFor(String platform, long userId) {
        UserSetting st = settingMapper.selectById(userId);
        if (st == null) {
            if (Platforms.BILIBILI.equals(platform)) {
                throw new BizException("检查 B站 关注需要登录 Cookie，请到「Cookie 管理」扫码登录后重试");
            }
            return null;
        }
        byte[] enc = null;
        if (Platforms.BILIBILI.equals(platform)) enc = st.getBilibiliCookieEnc();
        else if (Platforms.YOUTUBE.equals(platform)) enc = st.getYoutubeCookieEnc();
        String raw = enc == null ? null : crypto.decrypt(enc);
        if (raw == null || raw.isBlank()) {
            if (Platforms.BILIBILI.equals(platform)) {
                throw new BizException("检查 B站 关注需要登录 Cookie，请到「Cookie 管理」扫码登录后重试");
            }
            return null;
        }
        // 落到临时目录（yt-dlp --cookies 需要文件）
        Path dir;
        try {
            dir = java.nio.file.Files.createTempDirectory("v2n-follow-cookie");
        } catch (java.io.IOException e) {
            throw new BizException("Cookie 临时文件创建失败");
        }
        return YtDlpClient.buildCookieSpec(raw, dir);
    }

    /** 代理：仅 YouTube 需要（被墙）；B站直连 */
    private String proxyFor(String platform) {
        return Platforms.YOUTUBE.equals(platform) ? ytdlpProxy : null;
    }

    private static String normalizePlatform(String p) {
        String s = p == null ? "" : p.trim().toLowerCase();
        if (Platforms.BILIBILI.equals(s) || "b站".equals(s) || "bili".equals(s)) return Platforms.BILIBILI;
        if (Platforms.YOUTUBE.equals(s) || "yt".equals(s)) return Platforms.YOUTUBE;
        throw new BizException("暂只支持 B站 和 YouTube 的创作者关注");
    }

    /** 供 Controller 读取：本页最多检查多少个订阅 */
    public static int maxCheckPerPage() {
        return MAX_CHECK_PER_PAGE;
    }

    /** 一次性把某订阅的收件箱标记为全部已读（前端「全部忽略」用） */
    @Transactional
    public int skipAllNew(long userId, long subId) {
        CreatorSubscription s = ownSub(userId, subId);
        List<SubscriptionVideo> list = videoMapper.selectList(Wrappers.<SubscriptionVideo>lambdaQuery()
                .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                .eq(SubscriptionVideo::getState, SubscriptionVideo.STATE_NEW));
        for (SubscriptionVideo v : list) {
            videoMapper.markState(v.getId(), SubscriptionVideo.STATE_SKIPPED);
        }
        return list.size();
    }

    /**
     * 粘贴链接 → 创作者信息（2026-12-05-5/-6 用户需求）：
     * 关注页顶部粘贴框支持两类输入，都要**把平台/创作者/名称回填满**：
     *  · 创作者主页链接：B站 space/{uid} → 调 UP主信息接口补昵称+头像；
     *    YouTube @handle 或 /channel/UC… → yt-dlp flat 列表的 channel/channel_id（免 Cookie）
     *  · 单个视频链接：B站 view 接口的 owner.mid/name；YouTube 视频页需 Cookie（频道列表不需要）
     * 拿不到时抛可读异常，绝不给前端留空值让用户自己猜。
     */
    public FollowDtos.ResolveCreatorVO resolveCreator(long userId, String rawUrl) {
        // 2026-12-05-6：创作者主页 URL（space.bilibili.com/{uid}、youtube.com/@x）没有视频 ID，
        // Platforms.extractUrl 认不出来会返回 null —— 所以先做主页正则匹配，命中就直接用原始串。
        String raw = rawUrl == null ? "" : rawUrl.trim();
        // 兜底：用户可能只粘了一个裸 UID（纯数字）——按 B站 UP 主 UID 处理
        if (raw.matches("\\d{3,}")) {
            String cookie0 = rawCookie(userId, Platforms.BILIBILI);
            BilibiliClient.SpaceInfo info0 = bilibiliClient.spaceInfo(raw, cookie0);
            return new FollowDtos.ResolveCreatorVO(Platforms.BILIBILI, raw,
                    info0 == null ? null : info0.name(), info0 == null ? null : info0.face(), null);
        }
        boolean isCreatorHome = raw.matches(".*space\\.bilibili\\.com/\\d+.*")
                || raw.matches(".*youtube\\.com/(@[\\w.-]+|channel/UC[\\w-]+).*");
        String url = isCreatorHome ? raw : com.vid2note.common.util.Platforms.extractUrl(raw);
        if (url == null || url.isBlank()) {
            throw new BizException("没在输入里找到链接");
        }
        String platform = Platforms.detect(url);
        // ---- 主页链接优先（不依赖播放页，最稳） ----
        if (Platforms.BILIBILI.equals(platform)) {
            java.util.regex.Matcher sp = java.util.regex.Pattern
                    .compile("space\\.bilibili\\.com/(\\d+)").matcher(url);
            if (sp.find()) {
                String uid = sp.group(1);
                String cookie = rawCookie(userId, Platforms.BILIBILI);
                BilibiliClient.SpaceInfo info = bilibiliClient.spaceInfo(uid, cookie);
                if (info != null && info.name() != null && !info.name().isBlank()) {
                    return new FollowDtos.ResolveCreatorVO(Platforms.BILIBILI, uid, info.name(), info.face(), null);
                }
                // 拿不到昵称也照样返回 uid（前端弹窗里让用户补名称），不阻断关注
                return new FollowDtos.ResolveCreatorVO(Platforms.BILIBILI, uid, null, null, null);
            }
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            java.util.regex.Matcher ch = java.util.regex.Pattern
                    .compile("youtube\\.com/channel/(UC[\\w-]+)").matcher(url);
            java.util.regex.Matcher at = java.util.regex.Pattern
                    .compile("youtube\\.com/(@[\\w.-]+)").matcher(url);
            String uid = null;
            if (ch.find()) uid = ch.group(1);
            else if (at.find()) uid = at.group(1);
            if (uid != null) {
                // 频道 flat 列表免 Cookie，顺带拿频道名（probeCreator 只读顶层 channel 字段）
                CreatorListProbe.CreatorInfo info = listProbe.probeCreator(
                        Platforms.YOUTUBE, uid, cookieSpec(userId, Platforms.YOUTUBE), ytdlpProxy);
                if (info != null && info.name() != null && !info.name().isBlank()) {
                    return new FollowDtos.ResolveCreatorVO(Platforms.YOUTUBE,
                            info.uid() != null ? info.uid() : uid, info.name(), info.avatar(), null);
                }
                // 拿不到名称也返回 uid，弹窗里用户可手填
                return new FollowDtos.ResolveCreatorVO(Platforms.YOUTUBE, uid, null, null, null);
            }
        }
        if (Platforms.BILIBILI.equals(platform)) {
            String cookie = rawCookie(userId, Platforms.BILIBILI);
            YtDlpClient.ProbeResult pr;
            try {
                pr = bilibiliClient.probe(url, cookie);
            } catch (BizException e) {
                throw new BizException("识别 B站 视频作者失败：" + e.getMessage() + "（可改成粘贴创作者主页链接）");
            }
            if (pr.authorId() == null || pr.authorId().isBlank()) {
                throw new BizException("这个 B站 视频拿不到作者 ID，请改成粘贴创作者主页链接（space.bilibili.com/{uid}）");
            }
            return new FollowDtos.ResolveCreatorVO(Platforms.BILIBILI, pr.authorId(), pr.authorName(), null, pr.title());
        }
        if (Platforms.YOUTUBE.equals(platform)) {
            YtDlpClient.CookieSpec spec = cookieSpec(userId, Platforms.YOUTUBE);
            YtDlpClient.ProbeResult pr;
            try {
                pr = ytDlpClient.probe(url, spec, null, ytdlpProxy);
            } catch (BizException e) {
                // YouTube 播放页有「你不是机器人」校验：**拉单个视频必须带 Cookie**，
                // 而拉频道列表（flat）不需要。引导改贴频道链接比要求配 Cookie 更省事。
                throw new BizException("识别 YouTube 视频作者需要登录 Cookie（YouTube 对视频页有机器人校验）。"
                        + "更省事的办法：直接粘贴该频道的链接（youtube.com/@handle 或 /channel/UC…）——频道列表不需要 Cookie。");
            }
            if (pr.authorId() == null || pr.authorId().isBlank()) {
                throw new BizException("这个 YouTube 视频拿不到频道 ID，请改成粘贴频道链接");
            }
            return new FollowDtos.ResolveCreatorVO(Platforms.YOUTUBE, pr.authorId(), pr.authorName(), null, pr.title());
        }
        throw new BizException("暂不支持从该平台的视频链接识别创作者（目前支持 B站 / YouTube）");
    }

    /**
     * 频道排序落库（2026-12-05-7 用户需求：已订阅频道可拖动改序）。
     *  ids 是从上到下的完整顺序（前端把置顶与非置顶各自排好后合并传）；只写本用户的订阅。
     */
    @Transactional
    public void reorder(long userId, java.util.List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (int i = 0; i < ids.size(); i++) {
            subMapper.updateSortOrder(ids.get(i), userId, i);
        }
    }

    /** 创作者主页 URL（补查信息用；裸 UID/@handle 也能拼出正确主页） */
    private static String creatorHomeUrlOf(String platform, String uid) {
        if (Platforms.BILIBILI.equals(platform)) {
            return "https://space.bilibili.com/" + uid;
        }
        return CreatorListProbe.creatorHomeUrl(platform, uid);
    }

    /**
     * 编辑订阅（2026-12-05-8 用户需求：「回填右侧更多菜单加编辑订阅，可修改名称和头像」）。
     * 只允许改展示信息（名称/头像），不允许改 platform/creatorUid —— 那等于换一个订阅对象，
     * 应走取消 + 重新订阅（保留历史收件箱的正确归属）。
     */
    @Transactional
    /** YouTube 头像是否「存成了频道横幅」（2026-12-06）：横幅 URL 带 fcrop64=，且不含头像签名 -no-rj。
     *  用于懒补时识别并修正存量脏数据。B站 头像不受影响。 */
    private static boolean isWrongYoutubeAvatar(String platform, String avatar) {
        if (!Platforms.YOUTUBE.equals(platform) || avatar == null) return false;
        String u = avatar;
        if (!u.contains("yt3.") && !u.contains("googleusercontent")) return false;
        return u.contains("fcrop64=") && !u.contains("-no-rj");
    }

    public FollowDtos.SubVO updateSub(long userId, long subId, String creatorName, String avatar) {
        CreatorSubscription s = ownSub(userId, subId);
        if (creatorName != null) {
            String n = creatorName.trim();
            s.setCreatorName(n.isEmpty() ? null : (n.length() > 255 ? n.substring(0, 255) : n));
        }
        if (avatar != null) {
            String a = avatar.trim();
            s.setAvatar(a.isEmpty() ? null : (a.length() > 1024 ? a.substring(0, 1024) : a));
        }
        subMapper.updateById(s);
        int newCount = Math.toIntExact(videoMapper.selectCount(
                Wrappers.<SubscriptionVideo>lambdaQuery()
                        .eq(SubscriptionVideo::getSubscriptionId, s.getId())
                        .eq(SubscriptionVideo::getState, SubscriptionVideo.STATE_NEW)));
        return FollowDtos.SubVO.of(s, newCount);
    }

    /** 置顶 / 取消置顶（置顶项整体排前，置顶项之间仍按 sort_order 再排） */
    @Transactional
    public void setPinned(long userId, long subId, boolean pinned) {
        ownSub(userId, subId); // 归属校验
        subMapper.updatePinned(subId, userId, pinned ? 1 : 0);
    }

    /** 明文 Cookie（反查创作者用；无则 null，B站调用方会自己判断） */
    private String rawCookie(long userId, String platform) {
        UserSetting st = settingMapper.selectById(userId);
        if (st == null) return null;
        byte[] enc = Platforms.BILIBILI.equals(platform) ? st.getBilibiliCookieEnc() : st.getYoutubeCookieEnc();
        return enc == null ? null : crypto.decrypt(enc);
    }

    /** CookieSpec 版本（YouTube yt-dlp 需要文件形式） */
    private YtDlpClient.CookieSpec cookieSpec(long userId, String platform) {
        String raw = rawCookie(userId, platform);
        if (raw == null || raw.isBlank()) return null;
        try {
            return YtDlpClient.buildCookieSpec(raw, java.nio.file.Files.createTempDirectory("v2n-resolve-cookie"));
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** 建基线（首次关注时用；也供重试用） */
    @Transactional
    public void baseline(CreatorSubscription s, long userId) {
        YtDlpClient.CookieSpec cookie = cookieFor(s.getPlatform(), userId);
        String proxy = proxyFor(s.getPlatform());
        List<CreatorListProbe.ListItem> items = listProbe.listRecent(
                s.getPlatform(), s.getCreatorUid(), CHECK_WINDOW, cookie, proxy);
        Set<String> known = new HashSet<>(videoMapper.listKnownVideoIds(s.getId()));
        for (CreatorListProbe.ListItem it : items) {
            if (known.contains(it.videoId())) continue;
            insertFromList(s, it, SubscriptionVideo.STATE_BASELINE);
        }
        s.setBaselineDone(1);
        s.setLastCheckedAt(LocalDateTime.now());
        s.setLastResult("ok: 基线已建立（" + items.size() + " 条）");
        subMapper.updateById(s);
    }
}