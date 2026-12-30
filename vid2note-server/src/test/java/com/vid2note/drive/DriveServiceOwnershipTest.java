package com.vid2note.drive;

import com.vid2note.common.crypto.SecretCrypto;
import com.vid2note.common.exception.BizException;
import com.vid2note.task.VideoTaskMapper;
import com.vid2note.user.UserSetting;
import com.vid2note.user.UserSettingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** DriveService 归属/登录态与 cookie 清洗边界单测（不联网）。 */
class DriveServiceOwnershipTest {

    private UserSettingMapper settingMapper;
    private SecretCrypto crypto;
    private BaiduPanClient pan;
    private DriveService service;

    @BeforeEach
    void setUp() {
        settingMapper = Mockito.mock(UserSettingMapper.class);
        crypto = Mockito.mock(SecretCrypto.class);
        pan = Mockito.mock(BaiduPanClient.class);
        service = new DriveService(settingMapper, crypto, pan, Mockito.mock(VideoTaskMapper.class));
    }

    @Test
    void cookieOfReadsOnlyRequestedUsersSettingAndRejectsMissing() {
        UserSetting u1 = new UserSetting();
        u1.setUserId(1L);
        u1.setBaiduPanCookieEnc(new byte[]{1});
        when(settingMapper.selectById(1L)).thenReturn(u1);
        when(crypto.decrypt(ArgumentMatchers.any(byte[].class))).thenReturn("BDUSS=abc");
        assertEquals("BDUSS=abc", service.cookieOf(1L));
        verify(settingMapper).selectById(1L);
        verify(settingMapper, never()).selectById(2L);

        when(settingMapper.selectById(3L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.cookieOf(3L));
        assertTrue(missing.getMessage().contains("尚未连接百度网盘"));

        UserSetting bad = new UserSetting();
        bad.setUserId(4L);
        bad.setBaiduPanCookieEnc(new byte[]{2});
        when(settingMapper.selectById(4L)).thenReturn(bad);
        when(crypto.decrypt(bad.getBaiduPanCookieEnc())).thenThrow(new RuntimeException("bad cipher"));
        assertThrows(BizException.class, () -> service.cookieOf(4L));
    }

    @Test
    void logoutOnlyClearsRequestedUser() {
        service.logout(1L);
        verify(settingMapper).clearBaiduPanCookie(1L);
        verify(settingMapper, never()).clearBaiduPanCookie(2L);
    }

    @Test
    void importCookieRejectsInvalidBeforeCallingPanOrWriting() {
        BizException ex = assertThrows(BizException.class, () -> service.importCookie(1L, "STOKEN=only"));
        assertTrue(ex.getMessage().contains("BDUSS"));
        verify(pan, never()).bdstoken(any());
        verify(settingMapper, never()).insert(any(UserSetting.class));
        verify(settingMapper, never()).updateById(any(UserSetting.class));
    }
}
