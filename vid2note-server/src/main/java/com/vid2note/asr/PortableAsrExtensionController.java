package com.vid2note.asr;

import com.vid2note.common.api.Result;
import com.vid2note.common.exception.BizException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * 便携版本地语音识别扩展包接口（仅 portable profile 有服务实现；其它版本 status 返回 portable=false）。
 * Docker/MySQL 版内置 asr-sidecar 容器，不需要该入口。
 */
@RestController
@RequestMapping("/api/asr/local-extension")
public class PortableAsrExtensionController {

    private static final long MAX_UPLOAD_BYTES = 1536L * 1024 * 1024; // 1.5GB

    private final ObjectProvider<PortableAsrExtensionService> service;

    public PortableAsrExtensionController(ObjectProvider<PortableAsrExtensionService> service) {
        this.service = service;
    }

    private PortableAsrExtensionService require() {
        PortableAsrExtensionService s = service.getIfAvailable();
        if (s == null) {
            throw new BizException("仅 Windows 便携版支持本地语音识别扩展包（Docker 版已内置本地 FunASR 服务）");
        }
        return s;
    }

    @GetMapping("/status")
    public Result<PortableAsrExtensionService.StatusVO> status() {
        PortableAsrExtensionService s = service.getIfAvailable();
        return Result.ok(s == null ? PortableAsrExtensionService.StatusVO.notPortable() : s.status());
    }

    @PostMapping("/install")
    public Result<PortableAsrExtensionService.StatusVO> install() {
        return Result.ok(require().startInstall());
    }

    /** 手动选择本地 zip 安装（multipart/form-data，字段名 file） */
    @PostMapping(value = "/install-upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<PortableAsrExtensionService.StatusVO> installUpload(@RequestParam("file") MultipartFile file) throws Exception {
        PortableAsrExtensionService s = require();
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择扩展包 zip 文件");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new BizException("扩展包文件过大（上限 1.5GB）");
        }
        Path tmpDir = Path.of(System.getProperty("java.io.tmpdir")).resolve("vid2note-asr-upload");
        Files.createDirectories(tmpDir);
        Path dest = tmpDir.resolve("upload-" + UUID.randomUUID() + ".zip");
        file.transferTo(dest.toFile());
        return Result.ok(s.startInstallFromUpload(dest, file.getOriginalFilename()));
    }

    @PostMapping("/cancel")
    public Result<PortableAsrExtensionService.StatusVO> cancel() {
        return Result.ok(require().cancelInstall());
    }

    @DeleteMapping
    public Result<PortableAsrExtensionService.StatusVO> uninstall() {
        return Result.ok(require().uninstall());
    }

    @PostMapping("/activate")
    public Result<PortableAsrExtensionService.StatusVO> activate() {
        return Result.ok(require().activateLocal());
    }

    @PostMapping("/sidecar/start")
    public Result<PortableAsrExtensionService.StatusVO> startSidecar() {
        return Result.ok(require().startSidecar());
    }

    @PostMapping("/sidecar/stop")
    public Result<PortableAsrExtensionService.StatusVO> stopSidecar() {
        return Result.ok(require().stopSidecar());
    }
}
