package com.vid2note.file;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.file.dto.InitUploadReq;
import com.vid2note.file.dto.InitUploadVO;
import com.vid2note.file.dto.PartVO;
import com.vid2note.task.dto.TaskVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/upload")
public class UploadController {

    private final UploadService uploadService;

    public UploadController(UploadService uploadService) {
        this.uploadService = uploadService;
    }

    @PostMapping("/init")
    public Result<InitUploadVO> init(@AuthenticationPrincipal LoginUser user,
                                     @Valid @RequestBody InitUploadReq req) {
        return Result.ok(uploadService.init(user, req));
    }

    @PutMapping("/{uploadId}/{partNo}")
    public Result<PartVO> part(@AuthenticationPrincipal LoginUser user,
                               @PathVariable String uploadId,
                               @PathVariable int partNo,
                               HttpServletRequest request) {
        return Result.ok(uploadService.part(user, uploadId, partNo, request));
    }

    @PostMapping("/{uploadId}/complete")
    public Result<TaskVO> complete(@AuthenticationPrincipal LoginUser user,
                                   @PathVariable String uploadId,
                                   @RequestBody(required = false) Map<String, String> body) {
        String md5 = body == null ? null : body.get("md5");
        String templateId = body == null ? null : body.get("templateId");
        Long tplId = null;
        if (templateId != null && !templateId.isBlank()) {
            try {
                tplId = Long.parseLong(templateId.trim());
            } catch (NumberFormatException ignored) {
                // 非法值按默认模板处理
            }
        }
        Long groupId = null;
        String group = body == null ? null : body.get("groupId");
        if (group != null && !group.isBlank()) {
            try {
                groupId = Long.parseLong(group.trim());
            } catch (NumberFormatException ignored) {
                // 非法值按未分组处理
            }
        }
        return Result.ok(uploadService.complete(user, uploadId, md5, tplId, groupId));
    }
}
