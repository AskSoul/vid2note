package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.dto.CategoryVO;
import com.vid2note.task.dto.TaskVO;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务自定义分类服务（从 TaskService 拆出）：列表/计数、新建、重命名、删除、设置任务分类。
 */
@Service
public class TaskCategoryService {

    private final TaskCategoryMapper categoryMapper;
    private final VideoTaskMapper taskMapper;
    private final TaskService taskService;

    public TaskCategoryService(TaskCategoryMapper categoryMapper, VideoTaskMapper taskMapper, TaskService taskService) {
        this.categoryMapper = categoryMapper;
        this.taskMapper = taskMapper;
        this.taskService = taskService;
    }

    /** 用户分类列表（含各分类任务数，不含已删除任务） */
    public List<CategoryVO> categories(LoginUser user) {
        List<TaskCategory> cats = categoryMapper.selectList(
                new LambdaQueryWrapper<TaskCategory>().eq(TaskCategory::getUserId, user.id())
                        .orderByAsc(TaskCategory::getId));
        Map<Long, Long> counts = new HashMap<>();
        taskMapper.selectList(new LambdaQueryWrapper<VideoTask>()
                        .eq(VideoTask::getUserId, user.id()).ne(VideoTask::getStatus, TaskStatus.DELETED)
                        .isNotNull(VideoTask::getCategoryId))
                .forEach(t -> counts.merge(t.getCategoryId(), 1L, Long::sum));
        return cats.stream().map(c -> new CategoryVO(c.getId(), c.getName(), counts.getOrDefault(c.getId(), 0L))).toList();
    }

    public CategoryVO createCategory(LoginUser user, String name) {
        String n = name.trim();
        if (n.isEmpty()) {
            throw new BizException("分类名不能为空");
        }
        Long dup = categoryMapper.selectCount(new LambdaQueryWrapper<TaskCategory>()
                .eq(TaskCategory::getUserId, user.id()).eq(TaskCategory::getName, n));
        if (dup > 0) {
            throw new BizException("分类「" + n + "」已存在");
        }
        TaskCategory c = new TaskCategory();
        c.setUserId(user.id());
        c.setName(n);
        c.setCreatedAt(LocalDateTime.now());
        categoryMapper.insert(c);
        return new CategoryVO(c.getId(), c.getName(), 0);
    }

    public CategoryVO renameCategory(LoginUser user, long id, String name) {
        TaskCategory c = mustOwnedCategory(user, id);
        String n = name.trim();
        if (n.isEmpty()) {
            throw new BizException("分类名不能为空");
        }
        Long dup = categoryMapper.selectCount(new LambdaQueryWrapper<TaskCategory>()
                .eq(TaskCategory::getUserId, user.id()).eq(TaskCategory::getName, n).ne(TaskCategory::getId, id));
        if (dup > 0) {
            throw new BizException("分类「" + n + "」已存在");
        }
        c.setName(n);
        categoryMapper.updateById(c);
        return new CategoryVO(c.getId(), c.getName(), 0);
    }

    public void deleteCategory(LoginUser user, long id) {
        mustOwnedCategory(user, id);
        categoryMapper.clearCategoryRef(id); // 任务置为未分类
        categoryMapper.deleteById(id);
    }

    /** 设置/移出分类（categoryId 可为 null；updateById 跳过 null 列清不掉，需显式 set） */
    public TaskVO setCategory(LoginUser user, long id, Long categoryId) {
        taskService.getOwned(user, id); // 校验任务归属
        if (categoryId != null) {
            mustOwnedCategory(user, categoryId); // 校验分类归属
        }
        taskMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<VideoTask>()
                .eq(VideoTask::getId, id)
                .set(VideoTask::getCategoryId, categoryId)
                .set(VideoTask::getUpdatedAt, LocalDateTime.now()));
        return taskService.getOwned(user, id);
    }

    private TaskCategory mustOwnedCategory(LoginUser user, long id) {
        TaskCategory c = categoryMapper.selectById(id);
        if (c == null || c.getUserId() != user.id()) {
            throw new BizException("分类不存在");
        }
        return c;
    }
}
