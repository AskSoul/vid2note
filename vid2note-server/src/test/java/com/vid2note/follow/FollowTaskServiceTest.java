package com.vid2note.follow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.common.util.Platforms;
import com.vid2note.task.TaskGroup;
import com.vid2note.task.TaskGroupMapper;
import com.vid2note.task.TaskGroupService;
import com.vid2note.task.TaskService;
import com.vid2note.task.TaskStatus;
import com.vid2note.task.VideoTask;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.task.dto.TaskVO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 订阅来源任务去重/取消处理（移入分组/删除/共用保护）单测（不连库）。 */
class FollowTaskServiceTest {

    private static boolean mybatisInit;
    private static final long UID = 1L;
    private static final LoginUser USER = new LoginUser(UID, "a@b.c", "ADMIN");

    private TaskService taskService;
    private VideoTaskMapper taskMapper;
    private SubscriptionVideoMapper subscriptionVideoMapper;
    private CollectionVideoMapper collectionVideoMapper;
    private TaskGroupMapper groupMapper;
    private TaskGroupService taskGroupService;
    private FollowTaskService service;

    private static synchronized void initMybatis() {
        if (mybatisInit) return;
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, VideoTask.class);
        TableInfoHelper.initTableInfo(assistant, TaskGroup.class);
        TableInfoHelper.initTableInfo(assistant, SubscriptionVideo.class);
        TableInfoHelper.initTableInfo(assistant, CollectionVideo.class);
        mybatisInit = true;
    }

    @BeforeEach
    void setUp() {
        initMybatis();
        taskService = Mockito.mock(TaskService.class);
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        subscriptionVideoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        collectionVideoMapper = Mockito.mock(CollectionVideoMapper.class);
        groupMapper = Mockito.mock(TaskGroupMapper.class);
        taskGroupService = Mockito.mock(TaskGroupService.class);
        service = new FollowTaskService(taskService, taskMapper, subscriptionVideoMapper,
                collectionVideoMapper, groupMapper, taskGroupService);
        when(subscriptionVideoMapper.selectCount(any())).thenReturn(0L);
        when(collectionVideoMapper.selectCount(any())).thenReturn(0L);
    }

    private static VideoTask task(long id, String origin, Long groupId) {
        VideoTask t = new VideoTask();
        t.setId(id);
        t.setUserId(UID);
        t.setPlatform(Platforms.BILIBILI);
        t.setSourceUrl("https://www.bilibili.com/video/BV1" + String.format("%09d", id));
        t.setStatus(TaskStatus.DONE);
        t.setTaskOrigin(origin);
        t.setGroupId(groupId);
        t.setBoardOrder(null);
        return t;
    }

    private static SubscriptionVideo subVideo(long subId, Long taskId) {
        SubscriptionVideo v = new SubscriptionVideo();
        v.setId(System.nanoTime());
        v.setSubscriptionId(subId);
        v.setTaskId(taskId);
        return v;
    }

    private void stubChannelActionable(List<VideoTask> tasks) {
        when(subscriptionVideoMapper.selectList(any())).thenReturn(List.of(
                subVideo(10L, 1L), subVideo(10L, 2L), subVideo(10L, 3L), subVideo(10L, 4L), subVideo(10L, 5L)));
        when(taskMapper.selectBatchIds(any())).thenReturn(tasks);
        when(collectionVideoMapper.selectCount(any())).thenReturn(0L, 1L); // 任务3 被合集共用
    }

    private static CreatorSubscription channelSub() {
        CreatorSubscription s = new CreatorSubscription();
        s.setId(10L);
        s.setUserId(UID);
        s.setPlatform(Platforms.BILIBILI);
        s.setCreatorUid("uid1");
        s.setCreatorName("测试频道");
        return s;
    }

    @Test
    void normalizeVideoKey按平台规范化去重() {
        assertEquals("bili:BV1abcdefghi",
                FollowTaskService.normalizeVideoKey(Platforms.BILIBILI,
                        "https://www.bilibili.com/video/BV1abcdefghi?spm_id_from=333"));
        assertEquals("bili:BV1abcdefghi#p2",
                FollowTaskService.normalizeVideoKey(Platforms.BILIBILI,
                        "https://www.bilibili.com/video/BV1abcdefghi?p=2"));
        assertEquals("yt:dQw4w9WgXcQ",
                FollowTaskService.normalizeVideoKey(Platforms.YOUTUBE, "https://youtu.be/dQw4w9WgXcQ"));
    }

    @Test
    void 复用已有manual任务时保持manual且不新建() {
        VideoTask manual = task(7L, VideoTask.ORIGIN_MANUAL, 99L);
        when(taskMapper.selectList(any())).thenReturn(List.of(manual));
        long id = service.createTaskFromFollow(USER, Platforms.BILIBILI,
                "https://www.bilibili.com/video/BV1" + String.format("%09d", 7L) + "?p=1", -1L,
                VideoTask.ORIGIN_CHANNEL);
        assertEquals(7L, id);
        verify(taskService, never()).createFollowLinkTask(any(), anyString(), any(), anyString());
    }

    @Test
    void 无重复时新任务写入频道来源() {
        when(taskMapper.selectList(any())).thenReturn(List.of());
        TaskVO vo = Mockito.mock(TaskVO.class);
        when(vo.id()).thenReturn(88L);
        String url = "https://www.bilibili.com/video/BV1abcdefghij";
        when(taskService.createFollowLinkTask(USER, url, 5L, VideoTask.ORIGIN_CHANNEL)).thenReturn(vo);
        assertEquals(88L, service.createTaskFromFollow(USER, Platforms.BILIBILI, url, 5L, VideoTask.ORIGIN_CHANNEL));
    }

    @Test
    void 可操作任务统计排除manual已删除共用与已删除任务() {
        List<VideoTask> tasks = List.of(
                task(1L, VideoTask.ORIGIN_CHANNEL, null),
                task(2L, VideoTask.ORIGIN_MANUAL, null),
                task(3L, VideoTask.ORIGIN_CHANNEL, null),
                task(4L, VideoTask.ORIGIN_CHANNEL, null),
                task(5L, VideoTask.ORIGIN_CHANNEL, null));
        tasks.get(3).setStatus(TaskStatus.DELETED);
        tasks.get(4).setUserId(2L);
        stubChannelActionable(tasks);
        assertEquals(1, service.countChannelGeneratedTasks(UID, 10L));
    }

    @Test
    void 取消选none不改任务() {
        when(subscriptionVideoMapper.selectList(any())).thenReturn(List.of(subVideo(10L, 1L)));
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(task(1L, VideoTask.ORIGIN_CHANNEL, null)));
        service.handleChannelCancel(USER, channelSub(), null, null);
        verify(taskService, never()).delete(any(), anyLong());
        verify(taskMapper, never()).update(any(), any());
        verify(taskGroupService, never()).createGroup(any(), anyString(), anyList(), any(), anyString());
    }

    @Test
    void 取消选move新建同名工作台分组并清空来源() {
        when(subscriptionVideoMapper.selectList(any())).thenReturn(List.of(subVideo(10L, 1L)));
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(task(1L, VideoTask.ORIGIN_CHANNEL, null)));
        when(groupMapper.selectList(any())).thenReturn(List.of());
        service.handleChannelCancel(USER, channelSub(), "move", "merge");

        verify(taskGroupService).createGroup(USER, "测试频道", List.of(1L), null, TaskGroup.SCOPE_WORKBENCH);
        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), cap.capture());
        assertTrue(cap.getValue().getSqlSet().contains("task_origin"), cap.getValue().getSqlSet());
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue(VideoTask.ORIGIN_MANUAL));
    }

    @Test
    void 取消选move合并同名分组保留已有组内任务顺序() {
        when(subscriptionVideoMapper.selectList(any())).thenReturn(List.of(subVideo(10L, 1L)));
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(task(1L, VideoTask.ORIGIN_CHANNEL, null)));
        TaskGroup existing = new TaskGroup();
        existing.setId(50L);
        existing.setUserId(UID);
        existing.setScope(TaskGroup.SCOPE_WORKBENCH);
        existing.setName("测试频道");
        existing.setBoardOrder(2);
        when(groupMapper.selectList(any())).thenReturn(List.of(existing), List.of());
        VideoTask inGroup = task(90L, VideoTask.ORIGIN_MANUAL, 50L);
        inGroup.setBoardOrder(5);
        when(taskMapper.selectList(any())).thenReturn(List.of(inGroup));

        service.handleChannelCancel(USER, channelSub(), "move", "merge");

        verify(taskGroupService, never()).createGroup(any(), anyString(), anyList(), any(), anyString());
        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper, times(2)).update(isNull(), cap.capture());
        LambdaUpdateWrapper<VideoTask> assign = cap.getAllValues().get(0);
        assertTrue(assign.getSqlSet().contains("group_id"), assign.getSqlSet());
        assertTrue(assign.getParamNameValuePairs().containsValue(50L));
        assertTrue(assign.getParamNameValuePairs().containsValue(6)); // 追加到组尾
        assertTrue(cap.getAllValues().get(1).getSqlSet().contains("task_origin"));
    }

    @Test
    void 已手工分组任务只清空来源不搬组() {
        when(subscriptionVideoMapper.selectList(any())).thenReturn(List.of(subVideo(10L, 1L)));
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(task(1L, VideoTask.ORIGIN_CHANNEL, 77L)));
        service.handleChannelCancel(USER, channelSub(), "move", "merge");
        verify(taskGroupService, never()).createGroup(any(), anyString(), anyList(), any(), anyString());
        ArgumentCaptor<LambdaUpdateWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(taskMapper).update(isNull(), cap.capture());
        assertTrue(cap.getValue().getSqlSet().contains("task_origin"));
        assertTrue(!cap.getValue().getSqlSet().contains("group_id"));
        assertTrue(!cap.getValue().getParamNameValuePairs().containsValue(77L));
    }

    @Test
    void 同名分组选择新建时自动加序号() {
        when(subscriptionVideoMapper.selectList(any())).thenReturn(List.of(subVideo(10L, 1L)));
        when(taskMapper.selectBatchIds(any())).thenReturn(List.of(task(1L, VideoTask.ORIGIN_CHANNEL, null)));
        TaskGroup existing = new TaskGroup();
        existing.setId(50L);
        existing.setUserId(UID);
        existing.setScope(TaskGroup.SCOPE_WORKBENCH);
        existing.setName("测试频道");
        when(groupMapper.selectList(any())).thenReturn(List.of(existing), List.of());
        service.handleChannelCancel(USER, channelSub(), "move", "new");
        verify(taskGroupService).createGroup(USER, "测试频道 (2)", List.of(1L), null, TaskGroup.SCOPE_WORKBENCH);
    }

    @Test
    void 取消选delete只删除可操作任务() {
        List<VideoTask> tasks = List.of(
                task(1L, VideoTask.ORIGIN_CHANNEL, null),
                task(2L, VideoTask.ORIGIN_MANUAL, null),
                task(3L, VideoTask.ORIGIN_CHANNEL, null),
                task(4L, VideoTask.ORIGIN_CHANNEL, null),
                task(5L, VideoTask.ORIGIN_CHANNEL, null));
        tasks.get(3).setStatus(TaskStatus.DELETED);
        tasks.get(4).setUserId(2L);
        stubChannelActionable(tasks);
        service.handleChannelCancel(USER, channelSub(), "delete", null);
        verify(taskService).delete(eq(USER), eq(1L));
        verify(taskService, never()).delete(any(), eq(2L));
        verify(taskService, never()).delete(any(), eq(3L));
        verify(taskService, never()).delete(any(), eq(4L));
        verify(taskService, never()).delete(any(), eq(5L));
    }

    @Test
    void 非法action抛出业务异常() {
        BizException ex = assertThrows(BizException.class,
                () -> service.handleChannelCancel(USER, channelSub(), "bad", null));
        assertTrue(ex.getMessage().contains("不支持的任务处理方式"));
        assertThrows(BizException.class, () -> service.handleChannelCancel(USER, channelSub(), "move", "bad"));
    }
}
