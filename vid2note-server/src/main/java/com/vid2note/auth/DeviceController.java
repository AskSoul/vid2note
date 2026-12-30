package com.vid2note.auth;

import com.vid2note.common.api.Result;
import com.vid2note.common.exception.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

/**
 * 设备配对鉴权接口（#98 2026-12-26）：
 * GET  /api/device/auth-status          免鉴权：本机/已配对状态（前端启动门禁判断）
 * POST /api/device/pairing-code         本机或已配对设备：生成一次性配对码（5 分钟）
 * POST /api/device/pair                 免鉴权：配对码换长期设备 token（响应 JSON + HttpOnly Cookie）
 * GET  /api/device/devices              本机或已配对设备：已配对设备列表（当前用户）
 * PUT  /api/device/devices/{id}         重命名单个设备显示名称（body: {name}）
 * DELETE /api/device/devices/{id}       撤销单个设备
 * POST /api/device/devices/revoke-all   全部失效（可 keepCurrent=true 保留当前设备）
 * 令牌/配对码不打日志、不出现在列表响应中；Cookie HttpOnly + SameSite=Lax（HTTPS 下加 Secure）。
 */
@RestController
@RequestMapping("/api/device")
public class DeviceController {

    private static final Duration COOKIE_MAX_AGE = Duration.ofDays(180);

    private final DevicePairingService service;

    public DeviceController(DevicePairingService service) {
        this.service = service;
    }

    public record AuthStatusVO(boolean loopback, boolean paired, String deviceId, String deviceName) {
    }

    public record PairReq(String code, String deviceName) {
    }

    public record PairRespVO(String token, String deviceId, String deviceName, int expiresInDays) {
    }

    public record RenameReq(String name) {
    }

    public record RevokeAllReq(Boolean keepCurrent) {
    }

    public record RevokeAllVO(int revoked, List<DevicePairingService.DeviceVO> devices) {
    }

    @GetMapping("/auth-status")
    public Result<AuthStatusVO> authStatus(HttpServletRequest request) {
        boolean local = Boolean.TRUE.equals(request.getAttribute(DeviceAuthFilter.ATTR_LOCAL));
        String deviceId = (String) request.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID);
        String deviceName = (String) request.getAttribute(DeviceAuthFilter.ATTR_DEVICE_NAME);
        return Result.ok(new AuthStatusVO(local, deviceId != null, deviceId, deviceName));
    }

    @PostMapping("/pairing-code")
    public Result<DevicePairingService.PairCodeVO> pairingCode(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(service.createCode(user.id()));
    }

    @PostMapping("/pair")
    public Result<PairRespVO> pair(@RequestBody PairReq req, HttpServletRequest request,
                                   HttpServletResponse response) {
        if (req == null) {
            throw BizException.badRequest("请提供配对码");
        }
        String clientKey = clientKey(request);
        DevicePairingService.PairResult res = service.pair(req.code(), req.deviceName(), clientKey);
        writeCookie(request, response, res.token(), COOKIE_MAX_AGE);
        return Result.ok(new PairRespVO(res.token(), res.deviceId(), res.deviceName(),
                (int) COOKIE_MAX_AGE.toDays()));
    }

    @GetMapping("/devices")
    public Result<List<DevicePairingService.DeviceVO>> devices(@AuthenticationPrincipal LoginUser user,
                                                              HttpServletRequest request) {
        String currentId = (String) request.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID);
        return Result.ok(service.listDevices(user.id(), currentId));
    }

    @PutMapping("/devices/{id}")
    public Result<List<DevicePairingService.DeviceVO>> rename(@AuthenticationPrincipal LoginUser user,
                                                             @PathVariable String id,
                                                             @RequestBody(required = false) RenameReq req,
                                                             HttpServletRequest request) {
        if (req == null || req.name() == null || req.name().trim().isEmpty()) {
            throw BizException.badRequest("设备名称不能为空");
        }
        if (!service.renameDevice(user.id(), id, req.name())) {
            throw BizException.notFound("设备不存在或已撤销");
        }
        String currentId = (String) request.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID);
        return Result.ok(service.listDevices(user.id(), currentId));
    }

    @DeleteMapping("/devices/{id}")
    public Result<List<DevicePairingService.DeviceVO>> revoke(@AuthenticationPrincipal LoginUser user,
                                                             @PathVariable String id,
                                                             HttpServletRequest request,
                                                             HttpServletResponse response) {
        if (!service.revokeDevice(user.id(), id)) {
            throw BizException.notFound("设备不存在或已撤销");
        }
        String currentId = (String) request.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID);
        if (id != null && id.equals(currentId)) {
            clearCookie(request, response);
        }
        return Result.ok(service.listDevices(user.id(), currentId));
    }

    @PostMapping("/devices/revoke-all")
    public Result<RevokeAllVO> revokeAll(@AuthenticationPrincipal LoginUser user,
                                         @RequestBody(required = false) RevokeAllReq req,
                                         HttpServletRequest request,
                                         HttpServletResponse response) {
        String currentId = (String) request.getAttribute(DeviceAuthFilter.ATTR_DEVICE_ID);
        boolean keepCurrent = req != null && Boolean.TRUE.equals(req.keepCurrent());
        String keepId = keepCurrent ? currentId : null;
        int revoked = service.revokeAll(user.id(), keepId);
        if (!keepCurrent) {
            clearCookie(request, response);
        }
        List<DevicePairingService.DeviceVO> devices = service.listDevices(user.id(), keepId);
        return Result.ok(new RevokeAllVO(revoked, devices));
    }

    private static String clientKey(HttpServletRequest request) {
        String ip = request.getHeader("X-Real-IP");
        if (ip == null || ip.isBlank()) {
            ip = request.getRemoteAddr();
        }
        return ip;
    }

    private static boolean isSecure(HttpServletRequest request) {
        String proto = request.getHeader("X-Forwarded-Proto");
        return "https".equalsIgnoreCase(proto) || request.isSecure();
    }

    private static void writeCookie(HttpServletRequest request, HttpServletResponse response,
                                    String token, Duration maxAge) {
        ResponseCookie cookie = ResponseCookie.from(DeviceAuthFilter.COOKIE_NAME, token)
                .httpOnly(true)
                .secure(isSecure(request))
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private static void clearCookie(HttpServletRequest request, HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(DeviceAuthFilter.COOKIE_NAME, "")
                .httpOnly(true)
                .secure(isSecure(request))
                .sameSite("Lax")
                .path("/")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
