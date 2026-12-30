package com.vid2note.follow;

import com.vid2note.common.util.Platforms;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/** 创作者订阅展示信息补查（从 FollowService.listSubs/addSub 拆出，控制单函数阈值；行为不变）。 */
final class FollowSubProfileSupport {

    private static final Logger log = LoggerFactory.getLogger(FollowSubProfileSupport.class);

    private FollowSubProfileSupport() {
    }

    /** 创作者主页 URL（补查信息用；裸 UID/@handle 也能拼出正确主页） */
    static String creatorHomeUrlOf(String platform, String uid) {
        if (Platforms.BILIBILI.equals(platform)) {
            return "https://space.bilibili.com/" + uid;
        }
        return CreatorListProbe.creatorHomeUrl(platform, uid);
    }

    /** 存量订阅的头像/名称为空或头像存成 YouTube 频道横幅时懒补一次并落库。 */
    static void repairProfiles(long userId, List<CreatorSubscription> subs,
                               CreatorSubscriptionMapper subMapper, FollowService service) {
        for (CreatorSubscription s : subs) repairOne(userId, s, subMapper, service);
    }

    private static void repairOne(long userId, CreatorSubscription s,
                                  CreatorSubscriptionMapper subMapper, FollowService service) {
        boolean needName = s.getCreatorName() == null || s.getCreatorName().isBlank();
        boolean needAvatar = s.getAvatar() == null || s.getAvatar().isBlank();
        if (!needAvatar && isWrongYoutubeAvatar(s.getPlatform(), s.getAvatar())) needAvatar = true;
        if (!needName && !needAvatar) return;
        try {
            FollowDtos.ResolveCreatorVO info = service.resolveCreator(userId,
                    creatorHomeUrlOf(s.getPlatform(), s.getCreatorUid()));
            if (info != null && applyRepair(s, needName, needAvatar, info)) subMapper.updateById(s);
        } catch (Exception e) {
            log.debug("懒补创作者信息失败（忽略）: {} {}: {}", s.getPlatform(), s.getCreatorUid(), e.getMessage());
        }
    }

    private static boolean applyRepair(CreatorSubscription s, boolean needName, boolean needAvatar,
                                       FollowDtos.ResolveCreatorVO info) {
        boolean changed = false;
        if (needName && info.creatorName() != null && !info.creatorName().isBlank()) {
            s.setCreatorName(info.creatorName());
            changed = true;
        }
        if (needAvatar && info.avatar() != null && !info.avatar().isBlank()) {
            s.setAvatar(info.avatar());
            changed = true;
        }
        return changed;
    }

    /** 新增关注时名称/头像没传则自动补查一次；返回 [name, avatar]。 */
    static String[] fillProfile(long userId, String platform, String uid, String name, String avatar,
                                FollowService service) {
        if (name != null && !name.isBlank() && avatar != null && !avatar.isBlank()) {
            return new String[]{name, avatar};
        }
        try {
            FollowDtos.ResolveCreatorVO info = service.resolveCreator(userId, creatorHomeUrlOf(platform, uid));
            if (info != null) {
                if ((name == null || name.isBlank()) && info.creatorName() != null) name = info.creatorName();
                if ((avatar == null || avatar.isBlank()) && info.avatar() != null) avatar = info.avatar();
            }
        } catch (Exception e) {
            log.warn("订阅时补查创作者信息失败（不阻断订阅）: {} {}: {}", platform, uid, e.getMessage());
        }
        return new String[]{name, avatar};
    }

    private static boolean isWrongYoutubeAvatar(String platform, String avatar) {
        if (!Platforms.YOUTUBE.equals(platform) || avatar == null) return false;
        String u = avatar;
        if (!u.contains("yt3.") && !u.contains("googleusercontent")) return false;
        return u.contains("fcrop64=") && !u.contains("-no-rj");
    }
}
