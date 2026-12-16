package com.vid2note.asr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.api.Result;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 本地 ASR Sidecar 状态（首次引导页用）：转发 sidecar 的 /health，返回是否可用、是否桩模式、
 * 设备与模型是否已加载。sidecar 只在 compose 内网可达，前端不能直连，所以由后端代理。
 */
@RestController
@RequestMapping("/api/asr")
public class AsrStatusController {

    private static final Logger log = LoggerFactory.getLogger(AsrStatusController.class);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    private final AppProperties props;
    private final ObjectMapper om;

    public AsrStatusController(AppProperties props, ObjectMapper om) {
        this.props = props;
        this.om = om;
    }

    /** available=false 表示 sidecar 未启动/不可达（不影响云端 ASR 用户） */
    public record AsrStatusVO(boolean available, boolean stub, String device, boolean modelLoaded, String error) {
    }

    @GetMapping("/status")
    public Result<AsrStatusVO> status() {
        String base = props.getAsr().getSidecarUrl();
        if (base == null || base.isBlank()) {
            return Result.ok(new AsrStatusVO(false, false, null, false, "未配置 sidecar 地址"));
        }
        String url = base.replaceAll("/+$", "") + "/health";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return Result.ok(new AsrStatusVO(false, false, null, false, "HTTP " + resp.statusCode()));
            }
            JsonNode n = om.readTree(resp.body());
            return Result.ok(new AsrStatusVO(true,
                    n.path("stub").asBoolean(false),
                    n.path("device").asText(""),
                    n.path("model_loaded").asBoolean(false),
                    null));
        } catch (Exception e) {
            log.debug("ASR sidecar 状态查询失败: {}", e.toString());
            return Result.ok(new AsrStatusVO(false, false, null, false, e.getClass().getSimpleName()));
        }
    }
}
