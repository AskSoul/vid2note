package com.vid2note.auth;

/**
 * JWT 校验通过后放入 SecurityContext 的登录用户。
 * role：USER/ADMIN=员工（全功能 + 发货后台）、BUYER=买家（素材库订阅）、TOOL=预留。
 */
public record LoginUser(long id, String email, String role) {

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    /** 员工（存量自用 USER + ADMIN）：可用全部工具与管理端点 */
    public boolean isStaff() {
        return "USER".equals(role) || "ADMIN".equals(role);
    }
}
