package com.vid2note.user;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.common.exception.BizException;
import com.vid2note.user.dto.CookieCardVO;
import com.vid2note.user.dto.CookieCheckVO;
import com.vid2note.user.dto.CookieMetaReq;
import com.vid2note.user.dto.CookieQrStartVO;
import com.vid2note.user.dto.CookieQrStatusVO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Cookie管理（2026-11-20）：设置→Cookie管理 卡片页专用端点（员工专属，买家无 Cookie 管理面）。
 * Cookie 本体的保存/清除仍走既有 PUT /api/settings（六平台 xxxCookie/clearXxxCookie 字段），
 * 这里只提供卡片元数据、自检与扫码登录。
 */
@RestController
@RequestMapping("/api/settings/cookies")
public class CookieManageController {

    private final CookieManageService service;

    public CookieManageController(CookieManageService service) {
        this.service = service;
    }

    @GetMapping
    public Result<List<CookieCardVO>> list(@AuthenticationPrincipal LoginUser user) {
        requireStaff(user);
        return Result.ok(service.list(user.id()));
    }

    @PutMapping("/{platform}/meta")
    public Result<Void> saveMeta(@AuthenticationPrincipal LoginUser user, @PathVariable String platform,
                                 @RequestBody CookieMetaReq req) {
        requireStaff(user);
        service.saveMeta(user.id(), platform, req.expiresAt(), req.expireNote());
        return Result.ok();
    }

    @PostMapping("/{platform}/check")
    public Result<CookieCheckVO> check(@AuthenticationPrincipal LoginUser user, @PathVariable String platform) {
        requireStaff(user);
        return Result.ok(service.check(user.id(), platform));
    }

    @PostMapping("/{platform}/qr/start")
    public Result<CookieQrStartVO> qrStart(@AuthenticationPrincipal LoginUser user, @PathVariable String platform) {
        requireStaff(user);
        return Result.ok(service.qrStart(user.id(), platform));
    }

    @GetMapping("/qr/status")
    public Result<CookieQrStatusVO> qrStatus(@AuthenticationPrincipal LoginUser user, @RequestParam String ticket) {
        requireStaff(user);
        return Result.ok(service.qrPoll(user.id(), ticket));
    }

    private static void requireStaff(LoginUser user) {
        if (!user.isStaff()) {
            throw BizException.forbidden("仅员工可管理平台 Cookie");
        }
    }
}
