package com.vid2note.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.vid2note.auth.LoginUser;
import com.vid2note.follow.CreatorSubscriptionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 工作台合集视频任务显示开关的查询级过滤单测（不连库）。 */
class TaskQueryServiceTest {

    private static final LoginUser USER = new LoginUser(1L, "admin@vid2note.local", "ADMIN");

    private VideoTaskMapper taskMapper;
    private TaskQueryService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        MybatisTestSupport.init();
        taskMapper = Mockito.mock(VideoTaskMapper.class);
        ObjectProvider<CreatorSubscriptionMapper> subProvider = Mockito.mock(ObjectProvider.class);
        when(subProvider.getIfAvailable()).thenReturn(Mockito.mock(CreatorSubscriptionMapper.class));
        service = new TaskQueryService(taskMapper, subProvider, new TaskVoAssembler(Mockito.mock(com.vid2note.file.SignedUrlService.class)));
        when(taskMapper.selectPage(any(Page.class), any())).thenAnswer(inv -> inv.getArgument(0));
        when(taskMapper.selectList(any())).thenReturn(List.of());
    }

    private static String sqlOf(ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap) {
        return cap.getValue().getSqlSegment();
    }

    @Test
    void 分页列表开启排除合集任务时追加NOT_EXISTS过滤() {
        service.page(USER, new TaskPageQuery("ALL", 1, 20, false, null, null, false, true));
        ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(taskMapper).selectPage(any(Page.class), cap.capture());
        String sql = sqlOf(cap);
        assertTrue(sql.contains("collection_video"));
        assertTrue(sql.contains("collection_subscription"));
        assertTrue(sql.contains("cv.task_id = video_task.id"));
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue(1L));
    }

    @Test
    void 分页列表关闭排除合集任务时不加过滤() {
        service.page(USER, new TaskPageQuery("ALL", 1, 20, false, null, null, false, false));
        ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(taskMapper).selectPage(any(Page.class), cap.capture());
        assertFalse(sqlOf(cap).contains("collection_video"));
    }

    @Test
    void 分类计数开启排除合集任务时同口径过滤() {
        service.categoryCounts(USER, new TaskCategoryQuery(null, false, null, null, false, true));
        ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(taskMapper).selectList(cap.capture());
        String sql = sqlOf(cap);
        assertTrue(sql.contains("collection_video"));
        assertTrue(sql.contains("cv.task_id = video_task.id"));
    }

    @Test
    void 工作台普通列表传taskOrigin_manual只统计普通任务() {
        service.page(USER, new TaskPageQuery("ALL", 1, 20, false, null, null, false, false, "manual"));
        ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(taskMapper).selectPage(any(Page.class), cap.capture());
        assertTrue(sqlOf(cap).contains("task_origin"), sqlOf(cap));
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue("manual"));
    }

    @Test
    void 频道模式传authorId不传taskOrigin时不受manual过滤影响() {
        service.page(USER, new TaskPageQuery("ALL", 1, 20, false, null, "uid-channel", false, false, null));
        ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(taskMapper).selectPage(any(Page.class), cap.capture());
        assertFalse(sqlOf(cap).contains("task_origin"), sqlOf(cap));
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue("uid-channel"));
    }

    @Test
    void 分类计数传taskOrigin时同口径过滤() {
        service.categoryCounts(USER, new TaskCategoryQuery(null, false, null, null, false, false, "manual"));
        ArgumentCaptor<LambdaQueryWrapper<VideoTask>> cap = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(taskMapper).selectList(cap.capture());
        assertTrue(sqlOf(cap).contains("task_origin"), sqlOf(cap));
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue("manual"));
    }
}
