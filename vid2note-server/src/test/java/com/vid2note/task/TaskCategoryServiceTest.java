package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.dto.CategoryVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TaskCategoryService 单测（2026-12-25 M3.3 补齐）：分类列表计数/新建/重命名/删除/设置任务分类 */
class TaskCategoryServiceTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    private TaskCategoryMapper categoryMapper;
    private VideoTaskMapper taskMapper;
    private TaskService taskService;
    private TaskCategoryService service;

    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        categoryMapper = Mockito.mock(TaskCategoryMapper.class);
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        taskService = Mockito.mock(TaskService.class);
        service = new TaskCategoryService(categoryMapper, taskMapper, taskService);
    }

    private static TaskCategory cat(long id, long userId, String name) {
        TaskCategory c = new TaskCategory();
        c.setId(id);
        c.setUserId(userId);
        c.setName(name);
        return c;
    }

    @Test
    void categoriesCountsOnlyOwnedNonDeletedTasks() {
        when(categoryMapper.selectList(any())).thenReturn(List.of(cat(10, 1, "工作"), cat(11, 1, "学习")));
        VideoTask t1 = new VideoTask();
        t1.setCategoryId(10L);
        VideoTask t2 = new VideoTask();
        t2.setCategoryId(10L);
        when(taskMapper.selectList(any())).thenReturn(List.of(t1, t2));
        List<CategoryVO> out = service.categories(USER);
        assertEquals(2, out.size());
        assertEquals(10L, out.get(0).id());
        assertEquals("工作", out.get(0).name());
        assertEquals(2L, out.get(0).taskCount());
        assertEquals(0L, out.get(1).taskCount());
    }

    @Test
    void createCategoryTrimsAndRejectsBlankOrDuplicate() {
        BizException blank = assertThrows(BizException.class, () -> service.createCategory(USER, "   "));
        assertTrue(blank.getMessage().contains("分类名不能为空"));

        when(categoryMapper.selectCount(any())).thenReturn(1L);
        BizException dup = assertThrows(BizException.class, () -> service.createCategory(USER, " 工作 "));
        assertTrue(dup.getMessage().contains("分类「工作」已存在"));

        when(categoryMapper.selectCount(any())).thenReturn(0L);
        when(categoryMapper.insert(any(TaskCategory.class))).thenAnswer(inv -> {
            TaskCategory c = inv.getArgument(0);
            c.setId(20L);
            return 1;
        });
        CategoryVO created = service.createCategory(USER, "  学习  ");
        assertEquals(20L, created.id());
        assertEquals("学习", created.name());
        assertEquals(0L, created.taskCount());
        ArgumentCaptor<TaskCategory> cap = ArgumentCaptor.forClass(TaskCategory.class);
        verify(categoryMapper).insert(cap.capture());
        assertEquals(1L, cap.getValue().getUserId());
    }

    @Test
    void renameCategoryValidatesOwnershipBlankAndDuplicate() {
        when(categoryMapper.selectById(99L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.renameCategory(USER, 99L, "新名"));
        assertTrue(missing.getMessage().contains("分类不存在"));

        when(categoryMapper.selectById(10L)).thenReturn(cat(10, 2, "别人的"));
        BizException foreign = assertThrows(BizException.class, () -> service.renameCategory(USER, 10L, "新名"));
        assertTrue(foreign.getMessage().contains("分类不存在"));

        when(categoryMapper.selectById(10L)).thenReturn(cat(10, 1, "旧名"));
        BizException blank = assertThrows(BizException.class, () -> service.renameCategory(USER, 10L, " "));
        assertTrue(blank.getMessage().contains("分类名不能为空"));

        when(categoryMapper.selectCount(any())).thenReturn(1L);
        BizException dup = assertThrows(BizException.class, () -> service.renameCategory(USER, 10L, "已存在"));
        assertTrue(dup.getMessage().contains("分类「已存在」已存在"));

        when(categoryMapper.selectCount(any())).thenReturn(0L);
        CategoryVO renamed = service.renameCategory(USER, 10L, "  新名  ");
        assertEquals(10L, renamed.id());
        assertEquals("新名", renamed.name());
        verify(categoryMapper, times(4)).selectById(10L);
        verify(categoryMapper).updateById(any(TaskCategory.class));
    }

    @Test
    void deleteCategoryClearsRefsThenDeletes() {
        when(categoryMapper.selectById(10L)).thenReturn(cat(10, 1, "工作"));
        service.deleteCategory(USER, 10L);
        verify(categoryMapper).clearCategoryRef(10L);
        verify(categoryMapper).deleteById(10L);

        when(categoryMapper.selectById(11L)).thenReturn(cat(11, 2, "他人的"));
        assertThrows(BizException.class, () -> service.deleteCategory(USER, 11L));
        verify(categoryMapper, never()).deleteById(11L);
    }

    @Test
    void setCategoryValidatesTaskAndCategoryOwnership() {
        when(taskService.getOwned(USER, 100L)).thenReturn(null);
        when(categoryMapper.selectById(10L)).thenReturn(cat(10, 1, "工作"));
        when(taskMapper.update(isNull(), any())).thenReturn(1);

        service.setCategory(USER, 100L, 10L);
        verify(taskService, times(2)).getOwned(USER, 100L);
        verify(categoryMapper).selectById(10L);
        verify(taskMapper).update(isNull(), any());

        // categoryId=null（移出分类）不查分类表
        Mockito.clearInvocations(categoryMapper, taskMapper, taskService);
        service.setCategory(USER, 100L, null);
        verify(categoryMapper, never()).selectById(any());
        verify(taskMapper).update(isNull(), any());

        // 分类归属他人 → 拒绝
        when(categoryMapper.selectById(11L)).thenReturn(cat(11, 2, "别人的"));
        BizException ex = assertThrows(BizException.class, () -> service.setCategory(USER, 100L, 11L));
        assertTrue(ex.getMessage().contains("分类不存在"));
    }
}
