package com.vid2note.pipeline;

import com.vid2note.common.api.Result;
import com.vid2note.config.AppProperties;
import com.vid2note.task.TaskService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 内部端点：ASR Sidecar 分段进度回调（F5.3）。
 * 以共享 internal-token 鉴权，仅限内网容器间调用。
 */
@RestController
public class InternalController {

    private final TaskService taskService;
    private final AppProperties props;

    public InternalController(TaskService taskService, AppProperties props) {
        this.taskService = taskService;
        this.props = props;
    }

    @PostMapping("/internal/asr/progress")
    public Result<Void> asrProgress(@RequestParam long taskId,
                                    @RequestParam String token,
                                    @RequestBody(required = false) Map<String, Integer> body,
                                    HttpServletRequest request) {
        String headerToken = request.getHeader("X-Internal-Token");
        String given = token != null ? token : headerToken;
        // 恒时比较：避免逐字节短路比较泄漏 token 前缀匹配长度
        if (given == null || !java.security.MessageDigest.isEqual(
                given.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                props.getPipeline().getInternalToken().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            return Result.fail(40301, "invalid internal token");
        }
        int done = body == null || body.get("done") == null ? 0 : body.get("done");
        int total = body == null || body.get("total") == null ? 0 : body.get("total");
        taskService.transcribeProgress(taskId, done, total);
        return Result.ok();
    }
}
