package com.vid2note.user;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.user.dto.ModelHealthVO;
import com.vid2note.user.dto.ProviderDetailVO;
import com.vid2note.user.dto.ProviderModelReq;
import com.vid2note.user.dto.ProviderModelVO;
import com.vid2note.user.dto.ProviderReorderReq;
import com.vid2note.user.dto.ProviderRoleReq;
import com.vid2note.user.dto.ProviderSettingsVO;
import com.vid2note.user.dto.ProviderTestResult;
import com.vid2note.user.dto.ProviderVO;
import com.vid2note.user.dto.RemoteModelsVO;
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
 * 供应商设置（2026-12-21 参考 Mika 整合大模型 + 语音识别）：
 * 供应商账号 + 多模型 CRUD + 用途分配（大模型/AI 助手/语音识别）+ 模型测试 + 获取服务商模型列表。
 * 旧接口（GET ?kind= / enable / test）保留兼容。
 */
@RestController
@RequestMapping("/api/providers")
public class ProviderController {

    private final ProviderService providerService;

    public ProviderController(ProviderService providerService) {
        this.providerService = providerService;
    }

    /** 统一设置：全部供应商（含模型）与三个用途当前模型 */
    @GetMapping("/settings")
    public Result<ProviderSettingsVO> settings(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(providerService.settings(user));
    }

    /** 旧接口：按 kind 展开到模型层的列表（llm / asr / chat） */
    @GetMapping
    public Result<List<ProviderVO>> list(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam(required = false, defaultValue = "llm") String kind,
                                         @RequestParam(required = false) Boolean platform) {
        return Result.ok(providerService.list(user, kind, platform));
    }

    /** 新建供应商（可同时带多个模型） */
    @PostMapping
    public Result<ProviderDetailVO> create(@AuthenticationPrincipal LoginUser user,
                                           @RequestBody SaveProviderReq req) {
        return Result.ok(providerService.createProvider(user, req));
    }

    /** 编辑供应商账号配置（名称/Base URL/API Key/extra） */
    @PutMapping("/{id}")
    public Result<ProviderDetailVO> update(@AuthenticationPrincipal LoginUser user,
                                           @PathVariable long id,
                                           @RequestBody SaveProviderReq req) {
        return Result.ok(providerService.updateProvider(user, id, req));
    }

    @PostMapping("/{id}/enable")
    public Result<Void> enable(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        providerService.enable(user, id);
        return Result.ok();
    }

    /** 拖拽排序：ids 为供应商 id 顺序 */
    @PutMapping("/order")
    public Result<Void> reorder(@AuthenticationPrincipal LoginUser user,
                                @RequestBody ProviderReorderReq req) {
        providerService.reorder(user, req.kind(), req.ids());
        return Result.ok();
    }

    /** 设置用途使用的模型：role=llm/chat/asr；modelId=null 表示 chat 跟随大模型 / asr 本地兜底 */
    @PutMapping("/roles")
    public Result<Void> setRole(@AuthenticationPrincipal LoginUser user, @RequestBody ProviderRoleReq req) {
        providerService.setRole(user, req.role(), req.modelId());
        return Result.ok();
    }

    /** 供应商下添加模型 */
    @PostMapping("/{id}/models")
    public Result<ProviderModelVO> addModel(@AuthenticationPrincipal LoginUser user,
                                            @PathVariable long id,
                                            @RequestBody ProviderModelReq req) {
        return Result.ok(providerService.addModel(user, id, req));
    }

    /** 修改模型名 */
    @PutMapping("/models/{modelId}")
    public Result<ProviderModelVO> updateModel(@AuthenticationPrincipal LoginUser user,
                                               @PathVariable long modelId,
                                               @RequestBody ProviderModelReq req) {
        return Result.ok(providerService.updateModel(user, modelId, req));
    }

    @DeleteMapping("/models/{modelId}")
    public Result<Void> deleteModel(@AuthenticationPrincipal LoginUser user, @PathVariable long modelId) {
        providerService.deleteModel(user, modelId);
        return Result.ok();
    }

    /** 测试已保存模型连通性（显式测试：总是请求上游，结果落库） */
    @PostMapping("/models/{modelId}/test")
    public Result<ProviderTestResult> testModel(@AuthenticationPrincipal LoginUser user, @PathVariable long modelId) {
        return Result.ok(providerService.testModel(user, modelId));
    }

    /**
     * 模型自动可用性检测（2026-12-22 A+C）：
     * 服务端 10 分钟缓存 + 配额耗尽冷却（force=false 默认，打开模型面板/切换模型时后台调用）；
     * force=true 忽略缓存强制重检。
     */
    @PostMapping("/models/{modelId}/health")
    public Result<ModelHealthVO> checkModelHealth(@AuthenticationPrincipal LoginUser user,
                                                  @PathVariable long modelId,
                                                  @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(providerService.checkModelHealth(user, modelId, force));
    }

    /** 从服务商 /models 接口读取模型列表（用于添加模型时快速选择） */
    @PostMapping("/{id}/fetch-models")
    public Result<RemoteModelsVO> fetchRemoteModels(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(providerService.fetchRemoteModels(user, id));
    }

    /** 旧接口：测试（id 为模型 id） */
    @PostMapping("/{id}/test")
    public Result<ProviderTestResult> test(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        return Result.ok(providerService.test(user, id));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        providerService.deleteProvider(user, id);
        return Result.ok();
    }
}
