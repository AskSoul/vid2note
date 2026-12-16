package com.vid2note.user;

import com.vid2note.auth.LocalUserFilter;
import com.vid2note.auth.LoginUser;
import com.vid2note.auth.dto.UpdateProfileReq;
import com.vid2note.auth.dto.UserVO;
import com.vid2note.common.api.Result;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 2026-12-15 开源单用户化：账号体系移除后只保留「本地用户资料」。
 * 用户名（nickname）在设置→常规里编辑；不再有登录名/密码/兑换/会员。
 */
@RestController
@RequestMapping("/api/me")
public class UserController {

    private final UserMapper userMapper;

    public UserController(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    @GetMapping
    public Result<UserVO> me(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(UserVO.of(ensureLocalUser(user.id())));
    }

    @PutMapping
    public Result<UserVO> update(@AuthenticationPrincipal LoginUser user,
                                 @Valid @RequestBody UpdateProfileReq req) {
        User u = ensureLocalUser(user.id());
        u.setNickname(req.nickname().trim());
        u.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(u);
        return Result.ok(UserVO.of(u));
    }

    /** 开源版首次启动空库时自动创建本地用户（id 固定 1，无密码/无过期）。 */
    private User ensureLocalUser(Long id) {
        User u = userMapper.selectById(id);
        if (u != null) return u;
        u = new User();
        u.setId(LocalUserFilter.LOCAL_USER_ID);
        u.setAccountId("local");
        u.setPasswordHash("");
        u.setNickname("本地用户");
        u.setStatus(1);
        u.setRole(User.ROLE_ADMIN);
        u.setMustChangePassword(0);
        u.setCreatedAt(LocalDateTime.now());
        u.setUpdatedAt(LocalDateTime.now());
        userMapper.insert(u);
        return u;
    }
}
