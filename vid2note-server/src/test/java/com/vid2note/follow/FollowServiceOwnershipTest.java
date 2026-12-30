package com.vid2note.follow;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.pipeline.BilibiliClient;
import com.vid2note.pipeline.YtDlpClient;
import com.vid2note.task.TaskService;
import com.vid2note.user.UserSettingMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FollowService 订阅/视频归属校验矩阵单测（不连库）。 */
class FollowServiceOwnershipTest {

    private static boolean mybatisInit;
    private CreatorSubscriptionMapper subMapper;
    private SubscriptionVideoMapper videoMapper;
    private FollowTaskService followTaskService;
    private FollowService service;

    private static synchronized void initMybatis() {
        if (mybatisInit) return;
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, CreatorSubscription.class);
        TableInfoHelper.initTableInfo(assistant, SubscriptionVideo.class);
        mybatisInit = true;
    }

    @BeforeEach
    void setUp() {
        initMybatis();
        subMapper = Mockito.mock(CreatorSubscriptionMapper.class);
        videoMapper = Mockito.mock(SubscriptionVideoMapper.class);
        FollowPlatformSupport platformSupport = new FollowPlatformSupport(
                Mockito.mock(UserSettingMapper.class), Mockito.mock(SecretCrypto.class));
        followTaskService = Mockito.mock(FollowTaskService.class);
        service = new FollowService(subMapper, videoMapper, Mockito.mock(CreatorListProbe.class),
                platformSupport, Mockito.mock(TaskService.class), Mockito.mock(BilibiliClient.class),
                Mockito.mock(YtDlpClient.class), followTaskService, new FollowTestTx());
        ReflectionTestUtils.setField(service, "ytdlpProxy", "");
    }

    private static CreatorSubscription sub(long id, long userId) {
        CreatorSubscription s = new CreatorSubscription();
        s.setId(id);
        s.setUserId(userId);
        s.setPlatform("bilibili");
        s.setCreatorUid("u1");
        s.setEnabled(1);
        return s;
    }

    @Test
    void removeSubRejectsMissingAndForeignSubscription() {
        LoginUser user = new LoginUser(1L, "a@b.c", "ADMIN");
        when(subMapper.selectById(50L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.removeSub(user, 50L, "none", null));
        assertTrue(missing.getMessage().contains("关注不存在"));

        when(subMapper.selectById(51L)).thenReturn(sub(51L, 2L));
        BizException foreign = assertThrows(BizException.class, () -> service.removeSub(user, 51L, "none", null));
        assertTrue(foreign.getMessage().contains("关注不存在"));
        verify(followTaskService, never()).handleChannelCancel(any(), any(), any(), any());
        verify(videoMapper, never()).delete(any());
        verify(subMapper, never()).deleteById(anyLong());
    }

    @Test
    void setEnabledUpdatesOnlyOwnedSubscription() {
        CreatorSubscription own = sub(52L, 1L);
        when(subMapper.selectById(52L)).thenReturn(own);
        when(videoMapper.countNewForSub(52L, true)).thenReturn(0);
        FollowDtos.SubVO vo = service.setEnabled(1L, 52L, false);
        assertEquals(0, vo.enabled());
        verify(subMapper).updateById(own);

        when(subMapper.selectById(53L)).thenReturn(sub(53L, 2L));
        assertThrows(BizException.class, () -> service.setEnabled(1L, 53L, true));
    }

    @Test
    void setVideoStateRejectsForeignVideoAndInvalidState() {
        SubscriptionVideo vid = new SubscriptionVideo();
        vid.setId(60L);
        vid.setSubscriptionId(51L);
        when(videoMapper.selectById(60L)).thenReturn(vid);
        when(subMapper.selectById(51L)).thenReturn(sub(51L, 2L));

        BizException foreign = assertThrows(BizException.class, () -> service.setVideoState(1L, 60L, "new"));
        assertTrue(foreign.getMessage().contains("无权操作该视频"));
        verify(videoMapper, never()).markState(anyLong(), any());

        when(subMapper.selectById(51L)).thenReturn(sub(51L, 1L));
        BizException bad = assertThrows(BizException.class, () -> service.setVideoState(1L, 60L, "bad"));
        assertTrue(bad.getMessage().contains("不支持的状态"));
        verify(videoMapper, never()).markState(anyLong(), any());
    }

    @Test
    void setPinnedRejectsForeignSubscription() {
        when(subMapper.selectById(54L)).thenReturn(sub(54L, 2L));
        assertThrows(BizException.class, () -> service.setPinned(1L, 54L, true));
        verify(subMapper, never()).updatePinned(anyLong(), anyLong(), Mockito.anyInt());
    }
}
