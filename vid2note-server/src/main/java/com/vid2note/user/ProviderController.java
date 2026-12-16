package com.vid2note.user;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.user.dto.ProviderReorderReq;
import com.vid2note.user.dto.ProviderTestResult;
import com.vid2note.user.dto.ProviderVO;
import com.vid2note.user.dto.SaveProviderReq;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * 用户自配供应商（大模型 / 语音识别）：列表、增改、启用切换、删除、连通性测试。
 */
@RestController
@RequestMapping("/api/providers")
public class ProviderController {

    private final ProviderService providerService;

    public ProviderController(ProviderService providerService) {
        this.providerService = providerService;
    }

    @GetMapping
    public Result<List<ProviderVO>> list(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam String kind,
                                         @RequestParam(required = false) Boolean platform) {
        return Result.ok(providerService.list(user, kind, platform));
    }

    @PostMapping
    public Result<ProviderVO> create(@AuthenticationPrincipal LoginUser user,
                                     @RequestBody SaveProviderReq req) {
        return Result.ok(providerService.create(user, req));
    }

    @PutMapping("/{id}")
    public Result<ProviderVO> update(@AuthenticationPrincipal LoginUser user,
                                     @PathVariable long id,
                                     @RequestBody SaveProviderReq req) {
        return Result.ok(providerService.update(user, id, req));
    }

    @PostMapping("/{id}/enable")
    public Result<Void> enable(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        providerService.enable(user, id);
        return Result.ok();
    }

    @PutMapping("/order")
    public Result<Void> reorder(@AuthenticationPrincipal LoginUser user,
                                @RequestBody ProviderReorderReq req) {
        providerService.reorder(user, req.kind(), req.ids());
        return Result.ok();
    }

    @PostMapping("/{id}/test")
    public Result<ProviderTestResult> test(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(providerService.test(user, id));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        providerService.delete(user, id);
        return Result.ok();
    }
}
