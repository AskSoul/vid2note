package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.dto.GroupVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TaskGroupService 单测（2026-12-25 M3.3 补齐）：分组建/改/移动/归组与 scope 隔离 */
class TaskGroupServiceTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    private VideoTaskMapper taskMapper;
    private TaskGroupMapper groupMapper;
    private TaskService taskService;
    private TaskGroupService service;

    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        groupMapper = Mockito.mock(TaskGroupMapper.class);
        taskService = Mockito.mock(TaskService.class);
        service = new TaskGroupService(taskMapper, groupMapper, taskService);
    }

    private static TaskGroup group(long id, long userId, String scope, String name, Long parentId) {
        TaskGroup g = new TaskGroup();
        g.setId(id);
        g.setUserId(userId);
        g.setScope(scope);
        g.setName(name);
        g.setParentId(parentId);
        return g;
    }

    private static VideoTask task(long id, long userId) {
        VideoTask t = new VideoTask();
        t.setId(id);
        t.setUserId(userId);
        t.setStatus(TaskStatus.DONE);
        t.setArchived(0);
        return t;
    }

    @Test
    void normalizeFolderPathSplitsAndTrims() {
        assertNull(TaskGroupService.normalizeFolderPath(null));
        assertNull(TaskGroupService.normalizeFolderPath(" / \\ "));
        assertEquals("a/b/c", TaskGroupService.normalizeFolderPath(" a \\ b // c/ "));
        assertEquals("目录/子目录", TaskGroupService.normalizeFolderPath("/目录/子目录/"));
    }

    @Test
    void createGroupRejectsBlankAndDuplicateName() {
        BizException blank = assertThrows(BizException.class,
                () -> service.createGroup(USER, "  ", null, null, "workbench"));
        assertTrue(blank.getMessage().contains("分组名不能为空"));

        when(groupMapper.selectCount(any())).thenReturn(1L);
        BizException dup = assertThrows(BizException.class,
                () -> service.createGroup(USER, " 工作 ", null, null, "workbench"));
        assertTrue(dup.getMessage().contains("分组「工作」已存在"));
    }

    @Test
    void createGroupEmptyInsertsAtLayerFront() {
        when(groupMapper.selectCount(any())).thenReturn(0L);
        doAnswer(inv -> {
            TaskGroup g = inv.getArgument(0);
            g.setId(7L);
            return 1;
        }).when(groupMapper).insert(any(TaskGroup.class));
        when(taskService.layerExtremeOrder(1L, null, false, "workbench")).thenReturn(0);

        GroupVO vo = service.createGroup(USER, "  新组  ", null, null, "workbench");
        assertEquals(7L, vo.id());
        assertEquals("新组", vo.name());
        assertEquals(0L, vo.noteCount());
        assertEquals(-1, vo.boardOrder());
        assertNull(vo.parentId());
        verify(groupMapper).updateById(any(TaskGroup.class));
    }

    @Test
    void createGroupInNotesScopeOnlyWritesNotesBoardOrder() {
        when(groupMapper.selectCount(any())).thenReturn(0L);
        doAnswer(inv -> {
            TaskGroup g = inv.getArgument(0);
            g.setId(8L);
            return 1;
        }).when(groupMapper).insert(any(TaskGroup.class));
        when(taskService.layerExtremeOrder(1L, null, false, "notes")).thenReturn(2);

        GroupVO vo = service.createGroup(USER, "笔记组", null, null, "notes");
        assertEquals(8L, vo.id());
        assertEquals(1, vo.boardOrder());
        ArgumentCaptor<TaskGroup> cap = ArgumentCaptor.forClass(TaskGroup.class);
        verify(groupMapper).updateById(cap.capture());
        assertEquals(1, cap.getValue().getNotesBoardOrder());
        assertNull(cap.getValue().getBoardOrder());
    }

    @Test
    void renameGroupValidatesAndUpdates() {
        TaskGroup g = group(5L, 1L, "workbench", "旧名", null);
        g.setBoardOrder(3);
        when(taskService.mustOwnedGroup(USER, 5L)).thenReturn(g);

        BizException blank = assertThrows(BizException.class, () -> service.renameGroup(USER, 5L, " "));
        assertTrue(blank.getMessage().contains("分组名不能为空"));

        when(groupMapper.selectCount(any())).thenReturn(1L);
        BizException dup = assertThrows(BizException.class, () -> service.renameGroup(USER, 5L, "已存在"));
        assertTrue(dup.getMessage().contains("分组「已存在」已存在"));

        when(groupMapper.selectCount(any())).thenReturn(0L);
        GroupVO vo = service.renameGroup(USER, 5L, " 新名 ");
        assertEquals(5L, vo.id());
        assertEquals("新名", vo.name());
        assertEquals(3, vo.boardOrder());
        verify(groupMapper).updateById(g);
    }

    @Test
    void moveGroupRejectsSelfAndDescendant() {
        TaskGroup root = group(1L, 1L, "workbench", "根", null);
        when(taskService.mustOwnedGroup(USER, 1L)).thenReturn(root);
        BizException self = assertThrows(BizException.class, () -> service.moveGroup(USER, 1L, 1L));
        assertTrue(self.getMessage().contains("不能把分组移入它自己"));

        TaskGroup child = group(2L, 1L, "workbench", "子", 1L);
        when(taskService.mustOwnedGroup(USER, 2L, "workbench")).thenReturn(child);
        when(groupMapper.selectList(any())).thenReturn(List.of(child), List.of());
        BizException cycle = assertThrows(BizException.class, () -> service.moveGroup(USER, 1L, 2L));
        assertTrue(cycle.getMessage().contains("不能把分组移入它的子分组"));
    }

    @Test
    void moveGroupToTopAndUnderParentAssignsOrder() {
        TaskGroup g = group(3L, 1L, "workbench", "组", 9L);
        when(taskService.mustOwnedGroup(USER, 3L)).thenReturn(g);
        when(taskService.layerExtremeOrder(1L, null, false, "workbench")).thenReturn(5);
        GroupVO top = service.moveGroup(USER, 3L, null);
        assertEquals(4, top.boardOrder());
        assertNull(top.parentId());
        assertNull(g.getParentId());
        verify(groupMapper).updateById(g);

        TaskGroup child = group(4L, 1L, "workbench", "子组", null);
        when(taskService.mustOwnedGroup(USER, 4L)).thenReturn(child);
        when(taskService.mustOwnedGroup(USER, 9L, "workbench")).thenReturn(group(9L, 1L, "workbench", "父", null));
        when(groupMapper.selectList(any())).thenReturn(List.of());
        when(taskService.layerExtremeOrder(1L, 9L, false, "workbench")).thenReturn(-2);
        GroupVO under = service.moveGroup(USER, 4L, 9L);
        assertEquals(-3, under.boardOrder());
        assertEquals(9L, under.parentId());
        assertEquals(9L, child.getParentId());
    }

    @Test
    void setTaskGroupKeepsWorkbenchAndNotesFieldsIsolated() {
        VideoTask t1 = task(10L, 1L);
        when(taskService.mustOwned(USER, 10L)).thenReturn(t1);
        when(taskService.layerExtremeOrder(1L, null, false, "workbench")).thenReturn(0);
        when(taskService.toVO(t1)).thenReturn(null);

        service.setTaskGroup(USER, 10L, null, "workbench");
        assertNull(t1.getGroupId());
        assertEquals(-1, t1.getBoardOrder());
        assertNull(t1.getNotesGroupId());
        assertNull(t1.getNotesBoardOrder());
        verify(taskService).setGroupRef(any(), eq("workbench"), isNull());

        VideoTask t2 = task(11L, 1L);
        when(taskService.mustOwned(USER, 11L)).thenReturn(t2);
        when(taskService.mustOwnedGroup(USER, 5L, "notes")).thenReturn(group(5L, 1L, "notes", "笔记组", null));
        when(taskService.layerExtremeOrder(1L, 5L, false, "notes")).thenReturn(3);
        when(taskService.toVO(t2)).thenReturn(null);

        service.setTaskGroup(USER, 11L, 5L, "notes");
        assertEquals(5L, t2.getNotesGroupId());
        assertEquals(2, t2.getNotesBoardOrder());
        assertNull(t2.getGroupId());
        assertNull(t2.getBoardOrder());
        verify(taskService).setGroupRef(any(), eq("notes"), eq(5L));
    }

    @Test
    void groupsReportsScopedCountsAndTriggersSelfHeal() {
        TaskGroupService spy = Mockito.spy(new TaskGroupService(taskMapper, groupMapper, taskService));
        doNothing().when(spy).normalizeBoardIfNeeded(anyLong(), anyString());
        TaskGroup gw = group(7L, 1L, "workbench", "工作", null);
        gw.setBoardOrder(1);
        TaskGroup gn = group(8L, 1L, "notes", "笔记", null);
        gn.setNotesBoardOrder(2);
        when(groupMapper.selectList(any())).thenReturn(List.of(gw), List.of(gn));
        VideoTask tw1 = task(100L, 1L);
        tw1.setGroupId(7L);
        VideoTask tw2 = task(101L, 1L);
        VideoTask tn1 = task(102L, 1L);
        tn1.setNotesGroupId(8L);
        when(taskMapper.selectList(any())).thenReturn(List.of(tw1, tw2), List.of(tn1));

        List<GroupVO> work = spy.groups(USER, "workbench");
        List<GroupVO> notes = spy.groups(USER, "notes");
        assertEquals(1, work.size());
        assertEquals("工作", work.get(0).name());
        assertEquals(1L, work.get(0).noteCount());
        assertEquals(1, work.get(0).boardOrder());
        assertEquals(1, notes.size());
        assertEquals("笔记", notes.get(0).name());
        assertEquals(1L, notes.get(0).noteCount());
        assertEquals(2, notes.get(0).boardOrder());
        verify(spy).normalizeBoardIfNeeded(1L, "workbench");
        verify(spy).normalizeBoardIfNeeded(1L, "notes");
    }
}
