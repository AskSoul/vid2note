package com.vid2note.user;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 界面偏好账号级同步（2026-12-06）：手机端与电脑端共用同一份界面设置。
 *
 * 与 /api/settings 分开的原因：那边是强类型的业务配置（模型/Cookie/学习偏好，40+ 字段的 record），
 * 界面偏好是「一堆会持续增减的开关」，用 KV 接口扩展成本最低，也不污染 SaveSettingsReq。
 */
@RestController
@RequestMapping("/api/settings/ui-prefs")
public class UiPrefController {

    private final UiPrefService service;

    public UiPrefController(UiPrefService service) {
        this.service = service;
    }

    /** 全部界面偏好（键 → 值）。前端登录/进页时拉一次，覆盖本地 localStorage。 */
    @GetMapping
    public Result<Map<String, String>> getAll(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(service.getAll(user.id()));
    }

    /**
     * 批量写入。body 形如 {"v2n_show_level":"1","v2n_text_scale_sub":"1.1"}；
     * 值为 null 表示删除该键（回落到前端默认值）。
     *
     * 前端在「某项偏好变更」时防抖上报（不逐键一次请求，避免设置页连点时刷屏）。
     */
    @PutMapping
    public Result<Integer> save(@AuthenticationPrincipal LoginUser user,
                                @RequestBody Map<String, String> prefs) {
        return Result.ok(service.save(user.id(), prefs));
    }
}