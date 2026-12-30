package com.vid2note.asr;

import java.io.IOException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 云端语音识别（可选接入，用户自配）：OpenAI 兼容 POST {base}/audio/transcriptions，
 * response_format=verbose_json 带句级时间戳 → 直接映射为转写 Cue。
 * 覆盖 OpenAI Whisper / Groq / 硅基流动 / 自建 whisper server 等同协议服务。
 * 音频超 23MB（多数网关限制 25MB）时先用 ffmpeg 重编码 32k 压缩后上传。
 */
@Service
public class CloudAsrClient {

    private static final Logger log = LoggerFactory.getLogger(CloudAsrClient.class);

    /** 多数 OpenAI 兼容语音接口的上限为 25MB，留余量 */
    private static final long SIZE_LIMIT = 23L * 1024 * 1024;

    private final RestClient client;
    private final AppProperties props;
    private final ObjectMapper om;

    public CloudAsrClient(@Qualifier("cloudAsrRestClient") RestClient client, AppProperties props, ObjectMapper om) {
        this.client = client;
        this.props = props;
        this.om = om;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record VerboseResp(String text, List<Segment> segments, Double duration) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Segment(Double start, Double end, String text) {
    }

    public record TestResult(boolean ok, long latencyMs, String message) {
    }

    /** 转写主入口；任何失败抛 BizException（由 TranscribeStep 回退本地 FunASR） */
    public Transcript transcribe(Path audio, String baseUrl, String apiKey, String model) {
        Path upload = prepare(audio);
        try {
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("file", new FileSystemResource(upload));
            body.add("model", model);
            body.add("response_format", "verbose_json");

            String raw = client.post()
                    .uri(join(baseUrl, "/audio/transcriptions"))
                    .headers(h -> applyAuth(h, apiKey))
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .exchange((req, res) -> {
                        if (res.getStatusCode().isError()) {
                            String err = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                            throw new RestClientResponseException("HTTP " + res.getStatusCode().value(),
                                    res.getStatusCode().value(), res.getStatusText(), null,
                                    err.getBytes(StandardCharsets.UTF_8), null);
                        }
                        return new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                    });
            VerboseResp resp = om.readValue(raw, VerboseResp.class);

            List<Cue> cues = new ArrayList<>();
            if (resp.segments() != null) {
                for (Segment s : resp.segments()) {
                    String t = s.text() == null ? "" : s.text().trim();
                    double st = s.start() == null ? 0 : s.start();
                    double en = s.end() == null ? st : s.end();
                    if (!t.isEmpty() && en > st) {
                        cues.add(new Cue(st, en, t));
                    }
                }
            }
            if (cues.isEmpty() && resp.text() != null && !resp.text().isBlank()) {
                // 网关不支持 verbose_json 时退化为整段一条 cue（时间轴降级，文稿可用）
                cues.add(new Cue(0, resp.duration() == null ? 0 : resp.duration(), resp.text().trim()));
            }
            if (cues.isEmpty()) {
                throw new BizException("云端识别返回为空");
            }
            log.info("云端语音识别完成: model={}, cues={}", model, cues.size());
            return new Transcript(resp.duration(), cues);
        } catch (RestClientResponseException e) {
            log.warn("云端识别 HTTP 错误: status={}, body={}", e.getStatusCode(), snippet(e.getResponseBodyAsString()));
            throw new BizException("云端识别失败(" + e.getStatusCode().value() + "): " + snippet(e.getResponseBodyAsString()));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("云端识别调用失败: " + rootMessage(e));
        } finally {
            if (!upload.equals(audio)) {
                try {
                    Files.deleteIfExists(upload);
                } catch (Exception ignored) { /* 删除临时上传文件失败可忽略 */
                }
            }
        }
    }

    /** 连通性测试：GET /models（Bearer） */
    public TestResult test(String baseUrl, String apiKey) {
        long start = System.currentTimeMillis();
        try {
            client.get().uri(join(baseUrl, "/models"))
                    .headers(h -> applyAuth(h, apiKey))
                    .retrieve().toBodilessEntity();
            return new TestResult(true, System.currentTimeMillis() - start, "连通正常（models 接口）");
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()
                    && e.getStatusCode().value() != 401 && e.getStatusCode().value() != 403) {
                // /models 不存在但服务可达（部分自建网关），转写仍可用
                return new TestResult(true, System.currentTimeMillis() - start, "服务可达（models 端点不可用，转写接口可用即可）");
            }
            return fail(start, "HTTP " + e.getStatusCode().value() + ": " + snippet(e.getResponseBodyAsString()));
        } catch (Exception e) { /* 失败已通过 fail 返回错误信息 */
            return fail(start, rootMessage(e));
        }
    }

    /** 超 23MB 先重编码 16k 单声道 32k AAC（语音识别无损级压缩），返回待上传文件 */
    private Path prepare(Path audio) {
        Path tmp = null;
        try {
            if (Files.size(audio) <= SIZE_LIMIT) {
                return audio;
            }
            tmp = Files.createTempFile("asr_upload_", ".m4a");
            log.info("音频超 {}MB，重编码后上传: {} -> {}", SIZE_LIMIT / 1024 / 1024, audio.getFileName(), tmp.getFileName());
            Process p = new ProcessBuilder(
                    props.getFfmpegBin(), "-y", "-hide_banner", "-loglevel", "error",
                    "-i", audio.toString(),
                    "-vn", "-ac", "1", "-ar", "16000", "-c:a", "aac", "-b:a", "32k",
                    tmp.toString()).redirectErrorStream(false).start();
            if (!p.waitFor(10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new BizException("音频压缩超时");
            }
            if (p.exitValue() != 0 || !Files.isRegularFile(tmp)) {
                throw new BizException("音频压缩失败（云端接口限制 25MB）");
            }
            if (Files.size(tmp) > SIZE_LIMIT) {
                throw new BizException("音频压缩后仍超过 25MB 上限");
            }
            return tmp;
        } catch (BizException e) {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp); // 失败路径不残留系统临时目录
                } catch (IOException ignored) {
                }
            }
            throw e;
        } catch (Exception e) {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
            throw new BizException("音频预处理失败: " + rootMessage(e));
        }
    }

    private static void applyAuth(org.springframework.http.HttpHeaders h, String apiKey) {
        if (apiKey != null && !apiKey.isBlank()) {
            h.setBearerAuth(apiKey);
        }
    }

    private static String join(String base, String path) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return b + path;
    }

    private static TestResult fail(long start, String msg) {
        return new TestResult(false, System.currentTimeMillis() - start, msg);
    }

    private static String snippet(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replaceAll("\\s+", " ");
        return clean.length() > 200 ? clean.substring(0, 200) + "…" : clean;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
    }
}
