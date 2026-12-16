package com.vid2note.auth.dto;

import com.vid2note.user.User;

import java.time.LocalDateTime;

/**
 * 对外用户信息：账号 ID 为登录名；role=USER/ADMIN（员工）/BUYER（买家）；
 * expiresAt=会员到期（null=不限时）；mustChangePassword=1 时前端强制改密。
 */
public record UserVO(Long id, String email, String nickname, String accountId, String role,
                     LocalDateTime expiresAt, Integer mustChangePassword) {

    public static UserVO of(User u) {
        return new UserVO(u.getId(), u.getEmail(), u.getNickname(), u.getAccountId(), u.getRole(),
                u.getExpiresAt(), u.getMustChangePassword());
    }
}
