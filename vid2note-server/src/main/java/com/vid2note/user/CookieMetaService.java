package com.vid2note.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 平台 Cookie 卡片元数据读写（2026-11-20 Cookie管理改版）。
 * 被 SettingsService（保存/清除联动）与 CookieManageService（自检/扫码登录）共用，无相互依赖。
 */
@Service
public class CookieMetaService {

    private final PlatformCookieMetaMapper mapper;

    public CookieMetaService(PlatformCookieMetaMapper mapper) {
        this.mapper = mapper;
    }

    public PlatformCookieMeta find(long userId, String platform) {
        return mapper.selectOne(new LambdaQueryWrapper<PlatformCookieMeta>()
                .eq(PlatformCookieMeta::getUserId, userId)
                .eq(PlatformCookieMeta::getPlatform, platform));
    }

    /** Cookie 保存成功（扫码确认/粘贴导入）：刷新保存时间，作废旧检查结果 */
    public void markSaved(long userId, String platform) {
        PlatformCookieMeta m = findOrCreate(userId, platform);
        m.setSavedAt(LocalDateTime.now());
        m.setCheckedAt(null);
        m.setCheckOk(null);
        m.setCheckMsg(null);
        mapper.updateById(m);
    }

    /** Cookie 清除：整行删除（有效期/提示/检查记录随之清空） */
    public void clearMeta(long userId, String platform) {
        PlatformCookieMeta m = find(userId, platform);
        if (m != null) {
            mapper.deleteById(m.getId());
        }
    }

    /** 用户编辑有效期/过期提示 */
    public void updateMeta(long userId, String platform, LocalDateTime expiresAt, String expireNote) {
        PlatformCookieMeta m = findOrCreate(userId, platform);
        m.setExpiresAt(expiresAt);
        m.setExpireNote(expireNote == null || expireNote.isBlank() ? null : expireNote.strip());
        mapper.updateById(m);
    }

    /** 自检完成：记录结果（msg 截断到 255 防溢出） */
    public void markChecked(long userId, String platform, boolean ok, String msg) {
        PlatformCookieMeta m = findOrCreate(userId, platform);
        m.setCheckedAt(LocalDateTime.now());
        m.setCheckOk(ok ? 1 : 0);
        String t = msg == null ? "" : msg.strip();
        m.setCheckMsg(t.isEmpty() ? null : t.substring(0, Math.min(t.length(), 255)));
        mapper.updateById(m);
    }

    private PlatformCookieMeta findOrCreate(long userId, String platform) {
        PlatformCookieMeta m = find(userId, platform);
        if (m == null) {
            m = new PlatformCookieMeta();
            m.setUserId(userId);
            m.setPlatform(platform);
            mapper.insert(m);
        }
        return m;
    }
}
