package com.vid2note.follow;

import com.vid2note.common.exception.BizException;

import java.time.LocalDateTime;

/** 订阅条目「新视频 / 已查看 / 已忽略」状态机（创作者订阅与合集条目共用，2026-12-27）。 */
final class FollowViewedSupport {

    static final String ACTION_VIEWED = "viewed";
    private static final String STATE_NEW = "new";
    private static final String STATE_SKIPPED = "skipped";
    private static final String STATE_BACKLOG = "backlog";
    private static final String STATE_QUEUED = "queued";

    private FollowViewedSupport() {
    }

    static void apply(String state, String current,
                      Runnable markViewed, Runnable markNew, Runnable markSkipped) {
        if (ACTION_VIEWED.equals(state)) {
            if (!STATE_NEW.equals(current)) {
                throw new BizException("只有新视频可设为已查看");
            }
            markViewed.run();
            return;
        }
        if (STATE_NEW.equals(state)) {
            if (!STATE_NEW.equals(current) && !STATE_SKIPPED.equals(current) && !STATE_BACKLOG.equals(current)) {
                throw new BizException("不支持的状态");
            }
            markNew.run();
            return;
        }
        if (STATE_SKIPPED.equals(state)) {
            if (STATE_QUEUED.equals(current)) {
                throw new BizException("不支持的状态");
            }
            markSkipped.run();
            return;
        }
        throw new BizException("不支持的状态：" + state);
    }

    static LocalDateTime now() {
        return LocalDateTime.now();
    }
}
