package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.task.dto.TemplateReorderReq;
import com.vid2note.task.dto.TemplateReq;
import com.vid2note.task.dto.TemplateVO;
import jakarta.validation.Valid;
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

/** 总结模板 CRUD（设置页管理，创建任务时选用；builtin=1 时附带内置默认/灵活模板，模板下拉不需要） */
@RestController
@RequestMapping("/api/templates")
public class TemplateController {

    private final SummaryTemplateService templateService;

    public TemplateController(SummaryTemplateService templateService) {
        this.templateService = templateService;
    }

    @GetMapping
    public Result<List<TemplateVO>> list(@AuthenticationPrincipal LoginUser user,
                                         @RequestParam(name = "builtin", required = false, defaultValue = "false") boolean builtin) {
        return Result.ok(templateService.list(user, builtin));
    }

    @PostMapping
    public Result<TemplateVO> create(@AuthenticationPrincipal LoginUser user,
                                     @Valid @RequestBody TemplateReq req) {
        return Result.ok(templateService.create(user, req.name(), req.content()));
    }

    @PutMapping("/{id}")
    public Result<TemplateVO> update(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                     @Valid @RequestBody TemplateReq req) {
        return Result.ok(templateService.update(user, id, req.name(), req.content()));
    }

    @PutMapping("/order")
    public Result<Void> reorder(@AuthenticationPrincipal LoginUser user,
                                @RequestBody TemplateReorderReq req) {
        templateService.reorder(user, req.ids());
        return Result.ok(null);
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        templateService.delete(user, id);
        return Result.ok(null);
    }
}
