package com.vid2note.asr;

import com.vid2note.common.exception.BizException;
import com.vid2note.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ASR Provider 抽象的 Sidecar 实现（FunASR，技术文档 §5.3）。
 * 未来接云端 ASR（阿里/火山）时新增 Provider 实现即可，前端无感。
 */
@Service
public class AsrClient {

    private static final Logger log = LoggerFactory.getLogger(AsrClient.class);

    private final RestClient client;
    private final AppProperties props;

    public AsrClient(@Qualifier("asrRestClient") RestClient client, AppProperties props) {
        this.client = client;
        this.props = props;
    }

    /**
     * 同步转写；audioPath 为双方共享卷内的路径。
     * progressCallback 非空时，Sidecar 按分段回调进度（F5.3）。
     * diarize=true 时 sidecar 另加载 CAM++ 做全局声纹聚类，cue 带说话人编号（失败降级无编号）。
     */
    public Transcript transcribe(String audioPath, String lang, String progressCallback, boolean diarize) {
        Map<String, Object> body = new HashMap<>();
        body.put("audioPath", audioPath);
        body.put("lang", lang == null ? "zh" : lang);
        if (progressCallback != null && !progressCallback.isBlank()) {
            body.put("progressCallback", progressCallback);
        }
        body.put("diarize", diarize);
        try {
            Transcript resp = client.post()
                    .uri(props.getAsr().getSidecarUrl() + "/transcribe")
                    .body(body)
                    .retrieve()
                    .body(Transcript.class);
            if (resp == null || resp.cues() == null) {
                throw new BizException("转写服务返回为空");
            }
            return resp;
        } catch (RestClientResponseException e) {
            log.error("ASR 返回错误: status={}, body={}", e.getStatusCode(), e.getResponseBodyAsString());
            throw new BizException("转写服务返回错误(" + e.getStatusCode().value() + ")");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("ASR 服务不可用", e);
            throw new BizException("转写服务不可用，请确认 asr-sidecar 已启动");
        }
    }

    public record ReclusterResp(List<Cue> cues) {
    }

    /**
     * CAM++ 声纹二次聚类（2026-11-09）：对云端 ASR 说话人分离结果全局重排编号。
     * 背景：豆包 SSD 对部分音频把两个真实说话人过碎成多类（实测两人对白 10 类）、或把尾部
     * 零散句并丢（碎簇窗口外徽标置空）——本地声纹全局聚类统一归位（阈值同 FunASR 引擎 0.72）。
     * cue 时间轴=audioPath 绝对时间；sidecar 返回同序 cue（含 brk）；失败抛异常由调用方降级保留原编号。
     */
    public List<Cue> recluster(String audioPath, List<Cue> cues) {
        Map<String, Object> body = new HashMap<>();
        body.put("audioPath", audioPath);
        body.put("cues", cues);
        try {
            ReclusterResp resp = client.post()
                    .uri(props.getAsr().getSidecarUrl() + "/recluster")
                    .body(body)
                    .retrieve()
                    .body(ReclusterResp.class);
            if (resp == null || resp.cues() == null) {
                throw new BizException("二次聚类返回为空");
            }
            return resp.cues();
        } catch (RestClientResponseException e) {
            log.error("二次聚类返回错误: status={}, body={}", e.getStatusCode(), e.getResponseBodyAsString());
            throw new BizException("二次聚类返回错误(" + e.getStatusCode().value() + ")");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("二次聚类请求失败", e);
            throw new BizException("二次聚类请求失败，请确认 asr-sidecar 已启动");
        }
    }
}
