package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.common.util.StripedLocks;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.dto.TaskVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 任务分组与看板排序服务（从 TaskService 拆出）：
 * 工作台/笔记页各自独立的分组树（scope 分域）、文件夹批量建组、看板卡片/分组排序与读取自愈。
 */
@Service
public class TaskGroupService {

    private static final Logger log = LoggerFactory.getLogger(TaskGroupService.class);

    private final VideoTaskMapper taskMapper;
    private final TaskGroupMapper groupMapper;
    private final TaskService taskService;

    public TaskGroupService(VideoTaskMapper taskMapper, TaskGroupMapper groupMapper, TaskService taskService) {
        this.taskMapper = taskMapper;
        this.groupMapper = groupMapper;
        this.taskService = taskService;
    }

    /** 用户分组列表（含组内笔记数，不含已删除任务）；scope 分域 */
    public java.util.List<com.vid2note.task.dto.GroupVO> groups(LoginUser user, String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        // 与任务列表同样先自愈：两个接口并发取数时若只有一边自愈，会拿到「组卡=0 / 任务=0」这类
        // 一半新一半旧的序号（撞号并列 → 组卡在前），前端渲染就会看起来错位一轮
        normalizeBoardIfNeeded(user.id(), scope);
        java.util.List<TaskGroup> gs = groupMapper.selectList(
                new LambdaQueryWrapper<TaskGroup>().eq(TaskGroup::getUserId, user.id())
                        .eq(TaskGroup::getScope, scope)
                        .orderByAsc(TaskGroup::getId));
        Map<Long, Long> counts = new java.util.HashMap<>();
        taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, user.id()).ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .isNotNull(TaskService.taskGroupRefCol(scope)))
                .forEach(t -> {
                    Long gid = TaskGroup.SCOPE_NOTES.equals(scope) ? t.getNotesGroupId() : t.getGroupId();
                    if (gid != null) counts.merge(gid, 1L, Long::sum);
                });
        boolean notesScope = TaskGroup.SCOPE_NOTES.equals(scope);
        return gs.stream().map(g -> new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(),
                counts.getOrDefault(g.getId(), 0L),
                notesScope ? g.getNotesBoardOrder() : g.getBoardOrder(), g.getParentId())).toList();
    }

    /** 兼容旧调用（工作台） */
    public java.util.List<com.vid2note.task.dto.GroupVO> groups(LoginUser user) {
        return groups(user, TaskGroup.SCOPE_WORKBENCH);
    }

    /** 创建分组（可同时移入若干笔记，用于拖拽卡片合并建组；组排到该层最前） */
    public com.vid2note.task.dto.GroupVO createGroup(LoginUser user, String name, java.util.List<Long> taskIds) {
        return createGroup(user, name, taskIds, null);
    }

    public com.vid2note.task.dto.GroupVO createGroup(LoginUser user, String name, java.util.List<Long> taskIds,
                                                     Long parentGroupId) {
        return createGroup(user, name, taskIds, parentGroupId, TaskGroup.SCOPE_WORKBENCH);
    }

    /** 创建分组（可同时移入若干笔记；parentGroupId 非空 = 在该分组内建子分组，嵌套分组） */
    public com.vid2note.task.dto.GroupVO createGroup(LoginUser user, String name,
                                                     java.util.List<Long> taskIds, Long parentGroupId,
                                                     String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException("分组名不能为空");
        }
        // 重名校验只在同 scope 内（两页可以各有一个「LevelUp」）
        Long dup = groupMapper.selectCount(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, user.id()).eq(TaskGroup::getScope, scope).eq(TaskGroup::getName, n));
        if (dup > 0) {
            throw new BizException("分组「" + n + "」已存在");
        }
        TaskGroup g = new TaskGroup();
        g.setUserId(user.id());
        g.setScope(scope);
        g.setName(n);
        if (parentGroupId != null) {
            taskService.mustOwnedGroup(user, parentGroupId, scope); // 校验父分组归属与存在（同 scope）
            g.setParentId(parentGroupId);
        }
        g.setCreatedAt(java.time.LocalDateTime.now());
        groupMapper.insert(g);

        synchronized (boardLock(user.id())) {
            // 新组卡落位（2026-11-18 用户口径）：卡片合并建组时，组卡落在「合并发生的位置」——取被移入卡片
            // 的最小序号作锚点，该层序号 ≥ 锚点的卡整体 +1 让位，组卡占锚点；随后稠密落库压实。
            // 无移入卡片（分组管理里新建空组）保持原语义=层内最前（min-1）。
            java.util.List<VideoTask> moving = new java.util.ArrayList<>();
            Integer anchor = null;
            if (taskIds != null) {
                boolean isNotes = TaskGroup.SCOPE_NOTES.equals(scope);
                for (Long tid : taskIds) {
                    VideoTask mt = taskService.mustOwned(user, tid);
                    moving.add(mt);
                    Integer bo = isNotes ? mt.getNotesBoardOrder() : mt.getBoardOrder();
                    if (bo != null && (anchor == null || bo < anchor)) {
                        anchor = bo;
                    }
                }
            }
            boolean notesScope = TaskGroup.SCOPE_NOTES.equals(scope);
            if (!moving.isEmpty() && anchor != null) {
                shiftLayerOrders(user.id(), parentGroupId, anchor, 1, scope);
                if (notesScope) g.setNotesBoardOrder(anchor); else g.setBoardOrder(anchor);
                groupMapper.updateById(g);
            } else {
                // 空组/无序卡片兜底：层内最前（同层既有组卡与任务卡整体 +1 顺延；序号=移位后并集最小-1，
                // 不能硬编码 0：创建型序号是 min-1 可为负，硬编码 0 会与 +1 后的 -1 撞号）
                shiftLayerOrders(user.id(), parentGroupId, Integer.MIN_VALUE, 1, scope);
                int ord = taskService.layerExtremeOrder(user.id(), parentGroupId, false, scope) - 1;
                if (notesScope) g.setNotesBoardOrder(ord); else g.setBoardOrder(ord);
                groupMapper.updateById(g);
            }

            int order = 0;
            for (VideoTask mt : moving) {
                var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                        .eq(VideoTask::getId, mt.getId())
                        .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                // 顺序列按 scope 分开写（notes 只写 notes_board_order，不动工作台 board_order）
                if (notesScope) {
                    uw.set(VideoTask::getNotesBoardOrder, order++);
                } else {
                    uw.set(VideoTask::getBoardOrder, order++);
                }
                taskService.setGroupRef(uw, scope, g.getId()); // 按 scope 写 group_id / notes_group_id
                taskMapper.update(null, uw);
            }
            // 稠密化该层（被移入的卡离开本层留下空洞、腾位后的间隔一并压实）
            writeBoardSeq(user.id(), boardCanonical(user.id(), parentGroupId, scope));
            return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), moving.size(),
                    notesScope ? g.getNotesBoardOrder() : g.getBoardOrder(), g.getParentId());
        }
    }

    public com.vid2note.task.dto.GroupVO renameGroup(LoginUser user, long id, String name) {
        TaskGroup g = taskService.mustOwnedGroup(user, id);
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            throw new BizException("分组名不能为空");
        }
        // 重名只在同 scope 内判重（两页可各有一个同名分组）
        Long dup = groupMapper.selectCount(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, user.id())
                .eq(TaskGroup::getScope, TaskService.normScope(g.getScope()))
                .eq(TaskGroup::getName, n).ne(TaskGroup::getId, id));
        if (dup > 0) {
            throw new BizException("分组「" + n + "」已存在");
        }
        g.setName(n);
        groupMapper.updateById(g);
        boolean rgNotes = TaskGroup.SCOPE_NOTES.equals(TaskService.normScope(g.getScope()));
        return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), 0,
                rgNotes ? g.getNotesBoardOrder() : g.getBoardOrder(), g.getParentId());
    }

    /**
     * 删除分组（两种语义）：
     * - 解散（deleteTasks=false）：该组及所有后代子组一并删除；全部笔记回到「该组所在的上一层」（父分组，顶级组则回未分组），笔记本身不受影响；
     * - 真删（deleteTasks=true）：该组及所有后代子组连同组内全部笔记（含子分组内）永久删除（复用单任务删除：软删+取消流水线+异步清理文件与产物）。
     */
    public void deleteGroup(LoginUser user, long id, boolean deleteTasks) {
        TaskGroup g = taskService.mustOwnedGroup(user, id);
        // 作用域从被删分组自身取（前端不需要传）：解散只作用于该组所属的那棵分组树。
        // ★2026-12-06 分组隔离的关键点——在笔记页「解散分组」绝不会动工作台的分组与归属。
        String scope = TaskService.normScope(g.getScope());
        // 递归收集自身 + 所有后代组
        java.util.List<Long> doomed = new java.util.ArrayList<>();
        doomed.add(id);
        collectDescendants(user.id(), id, doomed);
        var refCol = TaskService.taskGroupRefCol(scope);
        if (deleteTasks) {
            java.util.List<VideoTask> victims = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                    .eq(VideoTask::getUserId, user.id()).in(refCol, doomed));
            for (VideoTask t : victims) {
                taskService.delete(user, t.getId());
            }
        } else {
            // 解散（2026-11-18 用户口径）：组内笔记落在「被解散分组原来的位置」——以组卡序号为锚点，
            // 目标层序号 ≥ 锚点的卡整体让位（+笔记数），笔记从锚点起连续编号（父组笔记在前、后代组次之，组内按序号序），
            // 不再清空序号跑到层首
            Long target = g.getParentId();
            java.util.List<VideoTask> release = new java.util.ArrayList<>();
            for (Long gid : doomed) {
                java.util.List<VideoTask> notes = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(refCol, gid));
                notes.sort((a, b) -> {
                    int oa = a.getBoardOrder() == null ? Integer.MAX_VALUE : a.getBoardOrder();
                    int ob = b.getBoardOrder() == null ? Integer.MAX_VALUE : b.getBoardOrder();
                    return oa != ob ? oa - ob : Long.compare(b.getId(), a.getId());
                });
                release.addAll(notes);
            }
            Integer gOrder = TaskGroup.SCOPE_NOTES.equals(scope) ? g.getNotesBoardOrder() : g.getBoardOrder();
            int base = gOrder == null ? 0 : gOrder;
            boolean relNotes = TaskGroup.SCOPE_NOTES.equals(scope);
            if (!release.isEmpty()) {
                shiftLayerOrders(user.id(), target, base, release.size(), scope);
                int cursor = base;
                for (VideoTask t2 : release) {
                    var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                            .eq(VideoTask::getId, t2.getId())
                            .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                    // 顺序列按 scope 分开写（notes 只写 notes_board_order）
                    if (relNotes) {
                        uw.set(VideoTask::getNotesBoardOrder, cursor++);
                    } else {
                        uw.set(VideoTask::getBoardOrder, cursor++);
                    }
                    taskService.setGroupRef(uw, scope, target); // 按 scope 落回上一层（另一页的归属完全不动）
                    taskMapper.update(null, uw);
                }
            }
        }
        for (Long gid : doomed) {
            groupMapper.deleteById(gid); // 解散：笔记已显式迁移到上一层，不再 clearGroupRef（那会把笔记清回未分组）
        }
        if (!deleteTasks) {
            // 解散后目标层稠密化（子分组卡删除后的空洞、让位后的间隔一并压实）
            writeBoardSeq(user.id(), boardCanonical(user.id(), g.getParentId(), scope));
        }
    }

    private void collectDescendants(long userId, long parentId, java.util.List<Long> out) {
        java.util.List<TaskGroup> children = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId).eq(TaskGroup::getParentId, parentId));
        for (TaskGroup c : children) {
            out.add(c.getId());
            collectDescendants(userId, c.getId(), out);
        }
    }

    /**
     * 移动分组到指定父层（文件系统式拖拽）：
     * parentGroupId=null 升为顶级；= 某分组 id 则挂为它的子分组；
     * 拖出子分组时前端传「当前所在分组的父 id」即可实现“只上移一层”。
     * 禁止移入自身或自身的后代分组（防成环）。
     */
    public com.vid2note.task.dto.GroupVO moveGroup(LoginUser user, long id, Long parentGroupId) {
        TaskGroup g = taskService.mustOwnedGroup(user, id);
        String scope = TaskService.normScope(g.getScope()); // 分组在自己那棵树里移动，不会跨到另一页
        if (parentGroupId == null) {
            g.setParentId(null);
            // 移出到顶层：排顶层最前（与笔记移出同语义；拖拽移出后前端会用 move 意图精确定位）
            int topOrder = taskService.layerExtremeOrder(user.id(), null, false, scope) - 1;
            if (TaskGroup.SCOPE_NOTES.equals(scope)) g.setNotesBoardOrder(topOrder); else g.setBoardOrder(topOrder);
            groupMapper.updateById(g);
            return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), 0, topOrder, null);
        }
        if (parentGroupId.longValue() == id) {
            throw new BizException("不能把分组移入它自己");
        }
        taskService.mustOwnedGroup(user, parentGroupId, scope); // 父分组必须同 scope（防跨页挂载）
        java.util.List<Long> descendants = new java.util.ArrayList<>();
        collectDescendants(user.id(), id, descendants);
        if (descendants.contains(parentGroupId)) {
            throw new BizException("不能把分组移入它的子分组");
        }
        g.setParentId(parentGroupId);
        // 挂为子分组：排该分组层最前（子分组卡与组内笔记卡共用序号空间，取并集最小-1）
        int childOrder = taskService.layerExtremeOrder(user.id(), parentGroupId, false, scope) - 1;
        if (TaskGroup.SCOPE_NOTES.equals(scope)) g.setNotesBoardOrder(childOrder); else g.setBoardOrder(childOrder);
        groupMapper.updateById(g);
        return new com.vid2note.task.dto.GroupVO(g.getId(), g.getName(), 0, childOrder, parentGroupId);
    }

    /** 移入/移出分组：一律排目标层最前（层内并集最小-1，笔记卡与子分组卡共用同一序号空间）；
     *  移出后如需精确落位（如拖到返回条插到原分组卡之前），前端再发 move 意图覆盖。
     *  2026-12-06：加 scope 参数——笔记页传 notes 时只改 notes_group_id，工作台归属不受影响。 */
    public TaskVO setTaskGroup(LoginUser user, long id, Long groupId) {
        return setTaskGroup(user, id, groupId, TaskGroup.SCOPE_WORKBENCH);
    }

    public TaskVO setTaskGroup(LoginUser user, long id, Long groupId, String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        VideoTask t = taskService.mustOwned(user, id);
        if (groupId != null) {
            taskService.mustOwnedGroup(user, groupId, scope); // 校验分组归属（且必须同 scope）
        }
        Integer finalOrder = taskService.layerExtremeOrder(user.id(), groupId, false, scope) - 1;
        var uw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
        // ★顺序列必须按 scope 分开写（2026-12-06）：notes 只写 notes_board_order，
        // 否则笔记页移组会把工作台的 board_order 一起改掉（实测踩过）
        if (notes) {
            uw.set(VideoTask::getNotesBoardOrder, finalOrder);
        } else {
            uw.set(VideoTask::getBoardOrder, finalOrder);
        }
        taskService.setGroupRef(uw, scope, groupId);
        taskMapper.update(null, uw);
        if (notes) {
            t.setNotesGroupId(groupId);
            t.setNotesBoardOrder(finalOrder);
        } else {
            t.setGroupId(groupId);
            t.setBoardOrder(finalOrder);
        }
        return taskService.toVO(t);
    }

    // ================= 文件夹批量建组（2026-11-08 文件夹上传/引入） =================

    /**
     * 文件夹路径 → 分组：每个文件夹映射一个分组、子文件夹映射子分组（路径段以 / 分隔）。
     * - 逐层 BFS 创建（同层内按名倒序建：createGroup 语义是新组占层内最前，倒序建最终板面呈 A,B,C 正序）
     * - 同名复用：同父层下同名分组直接复用（重复引入同一文件夹=增量并入，新任务落组尾）；
     *   名字被其他层占用时依次尝试「名 (2)」「名 (3)」直到可用（分组名用户级全局唯一）
     * - 返回 归一化文件夹路径 → 分组 id
     */
    public LinkedHashMap<String, Long> ensureFolderGroups(LoginUser user, Long rootParentId,
                                                           Collection<String> folderPaths) {
        // 归一化并展开中间层：入参只含「有文件的文件夹」，其祖先目录也要建组
        Set<String> all = new HashSet<>();
        for (String raw : folderPaths) {
            String p = normalizeFolderPath(raw);
            if (p == null) {
                continue;
            }
            StringBuilder acc = new StringBuilder();
            for (String seg : p.split("/")) {
                if (acc.length() > 0) {
                    acc.append('/');
                }
                acc.append(seg);
                all.add(acc.toString());
            }
        }
        if (all.isEmpty()) {
            return new LinkedHashMap<>();
        }
        // 按深度分层（树深优先于层内排序：父组 id 必须先建出来）
        TreeMap<Integer, List<String>> byDepth = new TreeMap<>();
        for (String p : all) {
            byDepth.computeIfAbsent(p.split("/").length, k -> new ArrayList<>()).add(p);
        }
        LinkedHashMap<String, Long> ids = new LinkedHashMap<>();
        for (List<String> layer : byDepth.values()) {
            layer.sort(String.CASE_INSENSITIVE_ORDER.reversed());
            for (String p : layer) {
                int slash = p.lastIndexOf('/');
                String parentPath = slash < 0 ? null : p.substring(0, slash);
                String name = slash < 0 ? p : p.substring(slash + 1);
                Long parentGroup = parentPath == null ? rootParentId : ids.get(parentPath);
                ids.put(p, ensureLeafGroup(user, parentGroup, name));
            }
        }
        return ids;
    }

    /** 文件夹路径归一：/ 或 \ 分段、去空段、段去首尾空格；空返回 null（散文件无文件夹归属） */
    public static String normalizeFolderPath(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : raw.split("[/\\\\]+")) {
            String t = seg.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(t);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 同父层同名分组复用（含历史后缀名：S1 已存在时再引入先试复用 S1 (2)）；被其他层占用则依次试「(2)」「(3)」… */
    private Long ensureLeafGroup(LoginUser user, Long parentGroupId, String name) {
        String candidate = name;
        int i = 2;
        for (;;) {
            // 同父层同名 → 复用（重复引入同一文件夹=增量并入）
            LambdaQueryWrapper<TaskGroup> same = new LambdaQueryWrapper<TaskGroup>()
                    .eq(TaskGroup::getUserId, user.id())
                    .eq(TaskGroup::getName, candidate);
            if (parentGroupId == null) {
                same.isNull(TaskGroup::getParentId);
            } else {
                same.eq(TaskGroup::getParentId, parentGroupId);
            }
            TaskGroup existing = groupMapper.selectList(same).stream().findFirst().orElse(null);
            if (existing != null) {
                return existing.getId();
            }
            // 候选名全局空闲 → 新建；被其他层占用 → 换下一个候选
            if (groupMapper.selectCount(new LambdaQueryWrapper<TaskGroup>()
                    .eq(TaskGroup::getUserId, user.id()).eq(TaskGroup::getName, candidate)) == 0) {
                return createGroup(user, candidate, null, parentGroupId).id();
            }
            candidate = name + " (" + i++ + ")";
        }
    }

    /** 文件夹建组后批量归位：taskIds 顺序即组内顺序（boardOrder=0..n，与 createGroup 的 taskIds 循环同款落序） */
    public void assignTasksToGroup(LoginUser user, Long groupId, List<Long> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return;
        }
        if (groupId != null) {
            taskService.mustOwnedGroup(user, groupId);
        }
        int order = 0;
        for (Long tid : taskIds) {
            taskService.mustOwned(user, tid);
            taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                    .eq(VideoTask::getId, tid)
                    .set(VideoTask::getGroupId, groupId)
                    .set(VideoTask::getBoardOrder, order++)
                    .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        }
    }

    /** 文件夹上传批量建组+归位（上传副本页签上传完成后调用）：返回归入分组的任务数 */
    public int assignFolderGroups(LoginUser user, com.vid2note.task.dto.GroupFolderTreeReq req) {
        List<com.vid2note.task.dto.GroupFolderTreeReq.FolderItem> items = req.items();
        List<String> paths = new ArrayList<>();
        for (var it : items) {
            String p = normalizeFolderPath(it.path());
            if (p != null) {
                paths.add(p);
            }
        }
        LinkedHashMap<String, Long> ids = ensureFolderGroups(user, req.rootParentId(), paths);
        int grouped = 0;
        for (var it : items) {
            Long gid = ids.get(normalizeFolderPath(it.path()));
            if (gid == null || it.taskIds() == null || it.taskIds().isEmpty()) {
                continue;
            }
            assignTasksToGroup(user, gid, it.taskIds());
            grouped += it.taskIds().size();
        }
        return grouped;
    }

    /**
     * ================= 工作台卡片序号（服务端权威） =================
     * 分组卡与笔记卡共用一个 board_order 整数空间，显示顺序=层内升序（并列时组卡在前、新建在前）。
     * 序号的唯一写入方是服务端：拖拽走「意图接口」（move/groupOrder，事务内重读整层、稠密落库），
     * 读取时自愈（normalizeBoardIfNeeded）——前端任何页签都不再整层写序号，多页签并发不再互相踩。
     */

    /** 每用户序号写入锁：自愈/移动/组卡重排都拿同一把锁，防止两个并发请求各算各的规范序互相覆盖（会话内静态，用户量小无争用） */
    private static final StripedLocks BOARD_LOCKS = new StripedLocks(64);
    private static Object boardLock(long userId) {
        return BOARD_LOCKS.of(userId);
    }

    /** 层内卡片引用（type: group/task） */
    private record BoardCard(String type, long id) {
        boolean isGroup() {
            return "group".equals(type);
        }
    }

    /** 某层（layerGroupId=null=顶层）的规范卡片序列：组卡+未归档笔记卡，按与前端 cmpCard 一致的比较器排序 */
    private java.util.List<BoardCard> boardCanonical(long userId, Long layerGroupId) {
        return boardCanonical(userId, layerGroupId, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：notes 作用域只看 notes 分组树 + notes_group_id 归属 */
    private java.util.List<BoardCard> boardCanonical(long userId, Long layerGroupId, String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        var refCol = TaskService.taskGroupRefCol(scope);
        java.util.List<TaskGroup> groups = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, scope)
                .isNull(layerGroupId == null, TaskGroup::getParentId)
                .eq(layerGroupId != null, TaskGroup::getParentId, layerGroupId));
        java.util.List<VideoTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 0));
        // 归档卡按其现有序号接在层尾：归档视图也要能拖拽（move 要在序列里找得到目标卡），
        // 非归档卡在前所以不影响主视图下标语义
        java.util.List<VideoTask> archivedTasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 1));
        record Item(int kind, Integer order, long id, java.time.LocalDateTime createdAt) {
        }
        java.util.List<Item> items = new java.util.ArrayList<>();
        boolean notesScope = TaskGroup.SCOPE_NOTES.equals(scope);
        for (TaskGroup g : groups) {
            // scope=notes 读 notes_board_order，工作台读 board_order（两列独立，2026-12-06 分组隔离）
            Integer ord = notesScope ? g.getNotesBoardOrder() : g.getBoardOrder();
            items.add(new Item(0, ord, g.getId(), null)); // kind 0=组卡（并列时在前）
        }
        for (VideoTask t : tasks) {
            Integer ord = notesScope ? t.getNotesBoardOrder() : t.getBoardOrder();
            items.add(new Item(1, ord, t.getId(), t.getCreatedAt()));
        }
        // 与前端 cmpCard 对齐：序号升序（null 最前）→ 组卡在前 → 组卡 id 降序 / 笔记 createdAt 降序+id 降序
        items.sort((a, b) -> {
            int oa = a.order() == null ? -1 : a.order();
            int ob = b.order() == null ? -1 : b.order();
            if (oa != ob) return oa - ob;
            if (a.kind() != b.kind()) return a.kind() - b.kind();
            if (a.kind() == 0) return Long.compare(b.id(), a.id());
            int c = b.createdAt().compareTo(a.createdAt());
            return c != 0 ? c : Long.compare(b.id(), a.id());
        });
        java.util.List<BoardCard> seq = new java.util.ArrayList<>();
        for (Item it : items) {
            seq.add(new BoardCard(it.kind() == 0 ? "group" : "task", it.id()));
        }
        archivedTasks.sort((a, b) -> {
            Integer oa = notesScope ? a.getNotesBoardOrder() : a.getBoardOrder();
            Integer ob = notesScope ? b.getNotesBoardOrder() : b.getBoardOrder();
            int ia = oa == null ? Integer.MAX_VALUE : oa;
            int ib = ob == null ? Integer.MAX_VALUE : ob;
            return ia != ib ? ia - ib : Long.compare(b.getId(), a.getId());
        });
        for (VideoTask t : archivedTasks) {
            seq.add(new BoardCard("task", t.getId()));
        }
        return seq;
    }

    /** 层内序号腾位/让位：该层（组卡+笔记卡）board_order ≥ fromOrder 的整体 +delta（插入卡时让位） */
    private void shiftLayerOrders(long userId, Long layerGroupId, int fromOrder, int delta) {
        shiftLayerOrders(userId, layerGroupId, fromOrder, delta, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06）：notes 作用域只推移 notes 分组树的组卡 + notes_group_id 归属的卡片 */
    private void shiftLayerOrders(long userId, Long layerGroupId, int fromOrder, int delta, String scopeIn) {
        if (delta == 0) {
            return;
        }
        String scope = TaskService.normScope(scopeIn);
        var refCol = TaskService.taskGroupRefCol(scope);
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        String gOrderCol = notes ? "notes_board_order" : "board_order";
        String tOrderCol = notes ? "notes_board_order" : "board_order";
        groupMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, scope)
                .isNull(layerGroupId == null, TaskGroup::getParentId)
                .eq(layerGroupId != null, TaskGroup::getParentId, layerGroupId)
                .ge(notes ? TaskGroup::getNotesBoardOrder : TaskGroup::getBoardOrder, fromOrder)
                .setSql(gOrderCol + " = " + gOrderCol + " + " + delta));
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .ge(notes ? VideoTask::getNotesBoardOrder : VideoTask::getBoardOrder, fromOrder)
                .setSql(tOrderCol + " = " + tOrderCol + " + " + delta));
    }

    /** 稠密落库一层序列（值未变化的行跳写） */
    private void writeBoardSeq(long userId, java.util.List<BoardCard> seq) {
        writeBoardSeq(userId, seq, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06）：notes 作用域写 notes_board_order，不碰工作台的 board_order */
    private void writeBoardSeq(long userId, java.util.List<BoardCard> seq, String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        int i = 0;
        for (BoardCard card : seq) {
            final int order = i;
            if (card.isGroup()) {
                var gw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<TaskGroup>()
                        .eq(TaskGroup::getId, card.id());
                if (notes) {
                    gw.and(w -> w.ne(TaskGroup::getNotesBoardOrder, order).or().isNull(TaskGroup::getNotesBoardOrder))
                            .set(TaskGroup::getNotesBoardOrder, order);
                } else {
                    gw.and(w -> w.ne(TaskGroup::getBoardOrder, order).or().isNull(TaskGroup::getBoardOrder))
                            .set(TaskGroup::getBoardOrder, order);
                }
                groupMapper.update(null, gw);
            } else {
                var tw = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                        .eq(VideoTask::getId, card.id());
                if (notes) {
                    tw.and(w -> w.ne(VideoTask::getNotesBoardOrder, order).or().isNull(VideoTask::getNotesBoardOrder))
                            .set(VideoTask::getNotesBoardOrder, order)
                            .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                } else {
                    tw.and(w -> w.ne(VideoTask::getBoardOrder, order).or().isNull(VideoTask::getBoardOrder))
                            .set(VideoTask::getBoardOrder, order)
                            .set(VideoTask::getUpdatedAt, java.time.LocalDateTime.now());
                }
                taskMapper.update(null, tw);
            }
            i++;
        }
    }

    /** 读取自愈：任一层存在 null 序号或撞号（组卡+未归档笔记卡之间）→ 按规范序重稠密化整层（归档任务排层尾）。
     *  在工作台列表读取时调用——服务端是序号唯一写入方，客户端拿到的永远是修好的棋盘。 */
    public void normalizeBoardIfNeeded(long userId) {
        normalizeBoardIfNeeded(userId, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：两棵分组树各自自愈，互不干扰 */
    public void normalizeBoardIfNeeded(long userId, String scopeIn) {
        synchronized (boardLock(userId)) {
            normalizeBoardLocked(userId, TaskService.normScope(scopeIn));
        }
    }

    private void normalizeBoardLocked(long userId, String scope) {
        boolean notes = TaskGroup.SCOPE_NOTES.equals(scope);
        var refCol = TaskService.taskGroupRefCol(scope);
        java.util.List<TaskGroup> groups = groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                .eq(TaskGroup::getUserId, userId)
                .eq(TaskGroup::getScope, scope));
        // 只取属于本作用域分组的任务（notes 用 notes_group_id / 工作台用 group_id）
        java.util.Set<Long> scopeGroupIds = new java.util.HashSet<>();
        for (TaskGroup g : groups) scopeGroupIds.add(g.getId());
        java.util.List<VideoTask> allTasks = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .isNotNull(refCol));
        java.util.List<VideoTask> tasks = new java.util.ArrayList<>();
        for (VideoTask t : allTasks) {
            Long gid = notes ? t.getNotesGroupId() : t.getGroupId();
            if (scopeGroupIds.contains(gid)) tasks.add(t);
        }
        // 未分组层（groupId=null）也要纳入自愈：两页的顶层未分组卡同样共用序号空间
        java.util.List<VideoTask> ungrouped = taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, userId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .isNull(refCol));
        tasks.addAll(ungrouped);
        java.util.Map<Long, java.util.List<TaskGroup>> groupsByLayer = new java.util.HashMap<>();
        for (TaskGroup g : groups) {
            groupsByLayer.computeIfAbsent(g.getParentId() == null ? -1L : g.getParentId(), k -> new java.util.ArrayList<>()).add(g);
        }
        java.util.Map<Long, java.util.List<VideoTask>> tasksByLayer = new java.util.HashMap<>();
        for (VideoTask t : tasks) {
            Long gid = notes ? t.getNotesGroupId() : t.getGroupId();
            tasksByLayer.computeIfAbsent(gid == null ? -1L : gid, k -> new java.util.ArrayList<>()).add(t);
        }
        java.util.Set<Long> layers = new java.util.HashSet<>();
        layers.addAll(groupsByLayer.keySet());
        layers.addAll(tasksByLayer.keySet());
        for (Long layer : layers) {
            Long layerGroupId = layer == -1L ? null : layer;
            // 不变量：层内全部卡片（组卡+笔记卡，含归档）的序号构成 0..n-1 的排列。
            // 违反=null / 撞号 / 有洞（删除卡后留下空缺）任一种 → 按规范序稠密重排。
            int total = groupsByLayer.getOrDefault(layer, java.util.List.of()).size()
                    + tasksByLayer.getOrDefault(layer, java.util.List.of()).size();
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            boolean anomalous = false;
            for (TaskGroup g : groupsByLayer.getOrDefault(layer, java.util.List.of())) {
                Integer o = notes ? g.getNotesBoardOrder() : g.getBoardOrder();
                if (o == null || !seen.add(o)) {
                    anomalous = true;
                    break;
                }
            }
            if (!anomalous) {
                for (VideoTask t : tasksByLayer.getOrDefault(layer, java.util.List.of())) {
                    Integer o = notes ? t.getNotesBoardOrder() : t.getBoardOrder();
                    if (o == null || !seen.add(o)) {
                        anomalous = true;
                        break;
                    }
                }
            }
            if (!anomalous && seen.size() == total) {
                for (int k = 0; k < total; k++) {
                    if (!seen.contains(k)) {
                        anomalous = true; // 有洞（如删除任务/卡片后留下的空缺序号）
                        break;
                    }
                }
            }
            if (!anomalous) {
                continue;
            }
            writeBoardSeq(userId, boardCanonical(userId, layerGroupId, scope), scope);
            log.info("序号自愈(服务端): scope={}, layer={}, cards={}", scope, layerGroupId, total);
        }
    }

    /** 拖拽落位（意图）：把卡片从规范序列移除后插到 index 位，事务内稠密落库 */
        /** 旧口径（绝对 index）——保留给内部调用；新调用方请用 BoardMoveReq 锚点版 */
    public void moveBoardCard(LoginUser user, Long layerGroupId, String type, long id, Integer index) {
        moveBoardCard(user, layerGroupId, type, id, index, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：笔记页拖拽只在自己那棵树的序列里重排 */
    public void moveBoardCard(LoginUser user, Long layerGroupId, String type, long id, Integer index, String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        synchronized (boardLock(user.id())) {
            moveBoardCardLocked(user, layerGroupId, type, id, index, scope);
        }
    }

    /** ★ 2026-12-08 锚点口径（唯一推荐路径）：只描述「插到哪张卡旁边」，与可见性过滤无关 */
    public void moveBoardCard(LoginUser user, com.vid2note.task.dto.BoardMoveReq req, String scopeIn) {
        if (req == null || req.type() == null || req.id() == null) {
            throw new BizException("移动参数不完整");
        }
        String scope = TaskService.normScope(scopeIn);
        synchronized (boardLock(user.id())) {
            moveBoardCardByAnchor(user, req, scope);
        }
    }

    /**
     * 按相对锚点落位（2026-12-08 重构核心）。
     *
     * 问题背景（为什么不再用绝对下标）：前端可见序列受筛选影响（实测同一用户的未分组卡：
     * 前端可见 10 张 / 服务端规范序列 23 张），两边下标空间不同；前端传 index=3 表示
     * 「可见序列第 3 位」，服务端却插到全量序列第 3 位，落点是另一张卡旁边 → 排序乱套。
     * 锚点语义只依赖「相邻卡片是谁」，因此在任何可见性过滤下都成立。
     *
     * 落位规则：
     *   anchorSide=before → 插到 anchor 之前；anchor 为 null → 该层最前
     *   anchorSide=after  → 插到 anchor 之后；anchor 为 null → 该层最后
     * 锚点找不到（已被删/挪到别的层）→ 回退到末尾并记录日志，便于排查。
     */
    private void moveBoardCardByAnchor(LoginUser user, com.vid2note.task.dto.BoardMoveReq req, String scope) {
        Long layerGroupId = req.layerGroupId();
        String type = req.type();
        long id = req.id();
        if (layerGroupId != null) {
            taskService.mustOwnedGroup(user, layerGroupId, scope);
        }
        var refCol = TaskService.taskGroupRefCol(scope);
        java.util.List<BoardCard> seq = boardCanonical(user.id(), layerGroupId, scope);

        BoardCard target = null;
        for (java.util.Iterator<BoardCard> it = seq.iterator(); it.hasNext(); ) {
            BoardCard c = it.next();
            if (c.type().equals(type) && c.id() == id) {
                target = c;
                it.remove();
                break;
            }
        }
        if (target == null) {
            throw new BizException("卡片不在当前层，请刷新后重试");
        }

        VideoTask targetTask = target.isGroup() ? null : taskMapper.selectById(target.id());
        boolean archivedTarget = targetTask != null && targetTask.getArchived() != null && targetTask.getArchived() == 1;

        String anchorType = req.anchorType();
        Long anchorId = req.anchorId();
        String side = req.anchorSide();
        int insertAt;
        boolean anchorResolved = false;

        if (anchorId != null && anchorType != null) {
            int anchorPos = -1;
            for (int i = 0; i < seq.size(); i++) {
                BoardCard c = seq.get(i);
                if (c.type().equals(anchorType) && c.id() == anchorId) {
                    anchorPos = i;
                    break;
                }
            }
            if (anchorPos >= 0) {
                anchorResolved = true;
                insertAt = "before".equalsIgnoreCase(side) ? anchorPos : anchorPos + 1;
            } else {
                // 锚点已失效（被删/被移到别的层）：回退末尾，不打乱前段
                log.warn("拖拽锚点失效，回退末尾: userId={}, scope={}, layer={}, anchor={}:{}",
                        user.id(), scope, layerGroupId, anchorType, anchorId);
                insertAt = seq.size();
            }
        } else {
            // 无锚点：before=最前 / after（或未指定）=最后
            insertAt = "before".equalsIgnoreCase(side) ? 0 : seq.size();
        }

        // 兼容旧口径：无锚点且给了 index 时按原意解释（移除自身后的序列下标）
        if (!anchorResolved && (anchorType == null || anchorId == null) && req.index() != null) {
            insertAt = Math.max(0, Math.min(req.index(), Math.max(0, seq.size() - 1)));
        }

        // 归档段落约束：归档卡必须落在层尾归档段落内；未归档卡不得插进归档段落
        long archivedCount = taskMapper.selectCount(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 1));
        int archStart = Math.max(0, seq.size() - (int) archivedCount);
        if (archivedTarget) {
            insertAt = Math.max(archStart, Math.min(insertAt, seq.size()));
        } else {
            insertAt = Math.max(0, Math.min(insertAt, archStart));
        }

        seq.add(Math.min(insertAt, seq.size()), target);
        writeBoardSeq(user.id(), seq, scope);
    }

    /** 旧口径实现（绝对 index）：保留供内部/兼容调用，新代码走 moveBoardCardByAnchor */
    private void moveBoardCardLocked(LoginUser user, Long layerGroupId, String type, long id, Integer index) {
        moveBoardCardLocked(user, layerGroupId, type, id, index, TaskGroup.SCOPE_WORKBENCH);
    }

    private void moveBoardCardLocked(LoginUser user, Long layerGroupId, String type, long id, Integer index, String scope) {
        if (layerGroupId != null) {
            taskService.mustOwnedGroup(user, layerGroupId, scope);
        }
        var refCol = TaskService.taskGroupRefCol(scope);
        java.util.List<BoardCard> seq = boardCanonical(user.id(), layerGroupId, scope);
        BoardCard target = null;
        for (java.util.Iterator<BoardCard> it = seq.iterator(); it.hasNext(); ) {
            BoardCard c = it.next();
            if (c.type().equals(type) && c.id() == id) {
                target = c;
                it.remove();
                break;
            }
        }
        if (target == null) {
            throw new BizException("卡片不在当前层，请刷新后重试");
        }
        VideoTask targetTask = target.isGroup() ? null : taskMapper.selectById(target.id());
        boolean archivedTarget = targetTask != null && targetTask.getArchived() != null && targetTask.getArchived() == 1;
        long archivedCount = taskMapper.selectCount(new LambdaQueryWrapper<VideoTask>()
                .eq(VideoTask::getUserId, user.id())
                .isNull(layerGroupId == null, refCol)
                .eq(layerGroupId != null, refCol, layerGroupId)
                .ne(VideoTask::getStatus, TaskStatus.DELETED)
                .eq(VideoTask::getArchived, 1));
        int offset = archivedTarget ? (int) (seq.size() - archivedCount) : 0;
        int span = archivedTarget ? (int) archivedCount : seq.size();
        int idx = offset + Math.max(0, Math.min(index == null ? span : index, span - 1));
        seq.add(Math.min(idx, seq.size()), target);
        writeBoardSeq(user.id(), seq, scope);
    }

/** 时间排序组卡重排（意图）：组卡新序合并进规范序列的组卡槽位（槽位保留、笔记卡不动），事务内稠密落库 */
    public void saveBoardGroupOrder(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds) {
        saveBoardGroupOrder(user, layerGroupId, groupIds, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离） */
    public void saveBoardGroupOrder(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds, String scopeIn) {
        String scope = TaskService.normScope(scopeIn);
        synchronized (boardLock(user.id())) {
            saveBoardGroupOrderLocked(user, layerGroupId, groupIds, scope);
        }
    }

    private void saveBoardGroupOrderLocked(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds) {
        saveBoardGroupOrderLocked(user, layerGroupId, groupIds, TaskGroup.SCOPE_WORKBENCH);
    }

    private void saveBoardGroupOrderLocked(LoginUser user, Long layerGroupId, java.util.List<Long> groupIds, String scope) {
        if (layerGroupId != null) {
            taskService.mustOwnedGroup(user, layerGroupId, scope);
        }
        java.util.List<BoardCard> seq = boardCanonical(user.id(), layerGroupId, scope);
        java.util.List<BoardCard> groupSlots = new java.util.ArrayList<>();
        for (BoardCard c : seq) {
            if (c.isGroup()) {
                groupSlots.add(c);
            }
        }
        java.util.List<BoardCard> queue = new java.util.ArrayList<>();
        java.util.Set<Long> used = new java.util.HashSet<>();
        for (Long gid : groupIds) {
            for (BoardCard c : groupSlots) {
                if (c.id() == gid && used.add(gid)) {
                    queue.add(c);
                    break;
                }
            }
        }
        for (BoardCard c : groupSlots) {
            if (used.add(c.id())) {
                queue.add(c);
            }
        }
        int qi = 0;
        for (int i = 0; i < seq.size(); i++) {
            if (seq.get(i).isGroup()) {
                seq.set(i, queue.get(qi++));
            }
        }
        writeBoardSeq(user.id(), seq, scope);
    }

    /**
     * @deprecated 旧版「前端整层顺序全量保存」已废弃：序号权威收归服务端后，任何客户端都不再整层写序号。
     * 保留端点返回成功是为了旧页签不报错（其写入本就会造成跨页签序号踩踏）。
     */
    public void saveBoardOrder(LoginUser user, java.util.List<com.vid2note.task.dto.BoardOrderReq.BoardOrderItem> items) {
        log.info("忽略旧版整层顺序保存（序号权威已收归服务端），items={}", items == null ? 0 : items.size());
    }


}
