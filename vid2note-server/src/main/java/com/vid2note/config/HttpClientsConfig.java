package com.vid2note.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * HTTP 客户端：
 * - llmClient：OpenAI 兼容协议调用（读超时 120s），连通性测试也走它（#37 撤销 /models
 *   捷径后以补全探测为唯一判定；思考型模型 1 token 实测 3~24s，不能套 10s 快速失败读超时）。
 *   401+WWW-Authenticate 在流式 POST 下会退化成 I/O 报错，由 LlmClient.chatDirect 文案改写兜底
 *   （彻底修法=换 JdkClientHttpRequestFactory，暂不动以防影响全部 LLM 流量）。
 * - asrClient：转写调用（长音频耗时分钟级，读超时 60min）
 */
@Configuration
public class HttpClientsConfig {

    @Bean
    public RestClient llmRestClient(AppProperties props) {
        return build(props.getLlm().getConnectTimeout(), props.getLlm().getReadTimeout());
    }

    @Bean
    public RestClient asrRestClient() {
        return build(Duration.ofSeconds(10), Duration.ofMinutes(60));
    }

    /** 云端语音识别（用户自配）：大文件上传 + 云端识别，读超时 15 分钟 */
    @Bean
    public RestClient cloudAsrRestClient() {
        return build(Duration.ofSeconds(10), Duration.ofMinutes(15));
    }

    /** 查词/翻译平台（有道智云/百度翻译，语言学习模式）：短请求，快速失败 */
    @Bean
    public RestClient dictRestClient() {
        return build(Duration.ofSeconds(5), Duration.ofSeconds(15));
    }

    private static RestClient build(Duration connect, Duration read) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout((int) connect.toMillis());
        f.setReadTimeout((int) read.toMillis());
        return RestClient.builder().requestFactory(f).build();
    }
}
