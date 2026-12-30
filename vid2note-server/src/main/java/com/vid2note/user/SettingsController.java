package com.vid2note.user;

import com.vid2note.asr.CloudAsrClient;
import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.llm.LlmClient;
import com.vid2note.user.dto.AsrTestReq;
import com.vid2note.user.dto.LlmTestReq;
import com.vid2note.user.dto.SaveSettingsReq;
import com.vid2note.user.dto.SettingsVO;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final SettingsService settingsService;
    private final TailscaleStatusService tailscaleStatusService;
    private final LanStatusService lanStatusService;

    public SettingsController(SettingsService settingsService, TailscaleStatusService tailscaleStatusService,
                              LanStatusService lanStatusService) {
        this.settingsService = settingsService;
        this.tailscaleStatusService = tailscaleStatusService;
        this.lanStatusService = lanStatusService;
    }

    @GetMapping
    public Result<SettingsVO> get(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(settingsService.get(user.id()));
    }

    @PutMapping
    public Result<Void> save(@AuthenticationPrincipal LoginUser user, @RequestBody SaveSettingsReq req) {
        // 开源单用户版：本地用户始终可写全部设置（不再有买家字段白名单）
        settingsService.save(user.id(), req);
        return Result.ok();
    }

    /** Tailscale 远程入口自动检测（#99 2026-12-26）：只读；未检测到/容器内无 CLI 返回 detected=false，不抛 500 */
    @GetMapping("/tailscale-status")
    public Result<TailscaleStatusService.TailscaleStatusVO> tailscaleStatus() {
        return Result.ok(tailscaleStatusService.status());
    }

    /** 局域网状态探测（#99 弹窗自动检测）：只探测 RFC1918 IP 的 8443 与证书 SAN，不抛 500 */
    @GetMapping("/lan-status")
    public Result<LanStatusService.LanStatusVO> lanStatus(@RequestParam String ip) {
        return Result.ok(lanStatusService.status(ip));
    }

    @PostMapping("/llm/test")
    public Result<LlmClient.LlmTestResult> test(@RequestBody LlmTestReq req) {
        return Result.ok(settingsService.test(req));
    }

    @PostMapping("/asr/test")
    public Result<CloudAsrClient.TestResult> testAsr(@RequestBody AsrTestReq req) {
        return Result.ok(settingsService.testAsr(req));
    }
}
