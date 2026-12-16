package com.vid2note.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;

/**
 * 界面偏好 KV（2026-12-06）。
 * 唯一键 (user_id, pref_key)，upsert 用「查-改/插 + 唯一键冲突兜底」实现，
 * 同时兼容 MySQL（Docker 版）与 SQLite（便携版）：两库的 upsert 语法互不兼容
 * （ON DUPLICATE KEY UPDATE / ON CONFLICT DO UPDATE），单机单用户场景先查后写足够。
 */
@Mapper
public interface UserUiPrefMapper extends BaseMapper<UserUiPref> {

    default int upsert(long userId, String key, String value) {
        LocalDateTime now = LocalDateTime.now();
        UserUiPref existing = selectOne(new LambdaQueryWrapper<UserUiPref>()
                .eq(UserUiPref::getUserId, userId)
                .eq(UserUiPref::getPrefKey, key));
        if (existing != null) {
            existing.setPrefValue(value);
            existing.setUpdatedAt(now);
            return updateById(existing);
        }
        UserUiPref row = new UserUiPref();
        row.setUserId(userId);
        row.setPrefKey(key);
        row.setPrefValue(value);
        row.setUpdatedAt(now);
        try {
            return insert(row);
        } catch (RuntimeException e) {
            // 并发下另一请求先插入：唯一键冲突后转为更新
            if (!isUniqueViolation(e)) {
                throw e;
            }
            UserUiPref again = selectOne(new LambdaQueryWrapper<UserUiPref>()
                    .eq(UserUiPref::getUserId, userId)
                    .eq(UserUiPref::getPrefKey, key));
            if (again == null) {
                return 0;
            }
            again.setPrefValue(value);
            again.setUpdatedAt(now);
            return updateById(again);
        }
    }

    private static boolean isUniqueViolation(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && (msg.contains("UNIQUE constraint failed")
                    || msg.contains("Duplicate entry") || msg.contains("SQLITE_CONSTRAINT"))) {
                return true;
            }
        }
        return false;
    }
}
