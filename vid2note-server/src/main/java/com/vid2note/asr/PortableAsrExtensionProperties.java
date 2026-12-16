package com.vid2note.asr;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 便携版本地语音识别扩展包下载配置（可配镜像）：
 * vid2note.portable.asr-extension.urls / sha256（环境变量 VID2NOTE_PORTABLE_ASR_EXTENSION_URLS / ..._SHA256）。
 * 另支持 data/config/asr-extension-urls.txt 每行一个镜像地址（优先于此处列表）。
 */
@ConfigurationProperties(prefix = "vid2note.portable.asr-extension")
public class PortableAsrExtensionProperties {

    private List<String> urls = new ArrayList<>();
    private String sha256 = "";

    public List<String> getUrls() {
        return urls;
    }

    public void setUrls(List<String> urls) {
        this.urls = urls == null ? new ArrayList<>() : urls;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256 == null ? "" : sha256.trim();
    }
}
