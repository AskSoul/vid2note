package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import org.springframework.stereotype.Component;

/** 看板层级/分组归属支撑（2026-12-25 T6 从 TaskService 拆出；行为不变）。 */
@Component
public class TaskBoardSupport {

    private final VideoTaskMapper taskMapper;
    private final TaskGroupMapper groupMapper;

    public TaskBoardSupport(VideoTaskMapper taskMapper, TaskGroupMapper groupMapper) {
        this.taskMapper = taskMapper;
        this.groupMapper = groupMapper;
    }

    static String normScope(String scope) {
        return TaskGroup.SCOPE_NOTES.equals(scope) ? TaskGroup.SCOPE_NOTES : TaskGroup.SCOPE_WORKBENCH;
    }

    /** 任务归属列名（scope=notes → notes_group_id，其余 → group_id） */
    static SFunction<VideoTask, Long> taskGroupRefCol(String scope) {
        return TaskGroup.SCOPE_NOTES.equals(normScope(scope))
                ? VideoTask::getNotesGroupId
                : VideoTask::getGroupId;
    }

    /** 写任务归属（按 scope 落对应列） */
    void setGroupRef(LambdaUpdateWrapper<VideoTask> w, String scope, Long groupId) {
        if (TaskGroup.SCOPE_NOTES.equals(normScope(scope))) {
            w.set(VideoTask::getNotesGroupId, groupId);
        } else {
            w.set(VideoTask::getGroupId, groupId);
        }
    }

    TaskGroup mustOwnedGroup(LoginUser user, long id) {
        TaskGroup g = groupMapper.selectById(id);
        if (g == null || g.getUserId() != user.id()) {
            throw new BizException("分组不存在");
        }
        return g;
    }

    /** scope 版（2026-12-06 分组隔离）：还要求分组属于该作用域，防止把任务挂到另一页的分组上 */
    TaskGroup mustOwnedGroup(LoginUser user, long id, String scopeIn) {
        TaskGroup g = mustOwnedGroup(user, id);
        if (!normScope(scopeIn).equals(normScope(g.getScope()))) {
            throw new BizException("分组不属于当前页面，请刷新后重试");
        }
        return g;
    }

    /**
     * 创建时单行落卡片序号：groupId=null（顶层）→ 当前层最小序号-1；groupId 非空 → 组内层并集最小-1。
     */
    void applyCreateGroup(LoginUser user, VideoTask task, Long groupId) {
        if (groupId == null) {
            task.setBoardOrder(layerExtremeOrder(user.id(), null, false) - 1);
            return;
        }
        mustOwnedGroup(user, groupId);
        task.setGroupId(groupId);
        task.setBoardOrder(layerExtremeOrder(user.id(), groupId, false) - 1);
    }

    /**
     * 某层（groupId=null=顶层未分组）非删除卡片序号极值；层为空或全 null 时返回 0。
     * 归档卡与未归档卡共用同一序号空间。
     */
    int layerExtremeOrder(long userId, Long groupId, boolean max) {
        return layerExtremeOrder(userId, groupId, max, TaskGroup.SCOPE_WORKBENCH);
    }

    /** scope 版（2026-12-06 分组隔离）：notes 作用域下按 notes_group_id 取极值、且只数 notes 分组树的组卡 */
    int layerExtremeOrder(long userId, Long groupId, boolean max, String scopeIn) {
        String scope = normScope(scopeIn);
        var refCol = taskGroupRefCol(scope);
        Integer best = null;
        for (java.util.List<? extends Object> rows : java.util.List.of(
                taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, userId)
                        .ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .isNull(groupId == null, refCol)
                        .eq(groupId != null, refCol, groupId)),
                groupMapper.selectList(new LambdaQueryWrapper<TaskGroup>()
                        .eq(TaskGroup::getUserId, userId)
                        .eq(TaskGroup::getScope, scope)
                        .isNull(groupId == null, TaskGroup::getParentId)
                        .eq(groupId != null, TaskGroup::getParentId, groupId)))) {
            for (Object row : rows) {
                Integer o = row instanceof VideoTask t ? t.getBoardOrder()
                        : row instanceof TaskGroup g ? g.getBoardOrder() : null;
                if (o == null) {
                    continue;
                }
                best = best == null ? o : (max ? Math.max(best, o) : Math.min(best, o));
            }
        }
        return best == null ? 0 : best;
    }
}
