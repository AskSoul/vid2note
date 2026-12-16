package com.vid2note.pipeline;

import com.vid2note.task.TaskArtifact;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 步骤2：抽音轨（F4.2/§5.2）：16k 单声道 m4a，FunASR 最佳输入。
 */
@Component
@Order(20)
public class ExtractAudioStep implements PipelineStep {

    private final FfmpegClient ffmpeg;

    public ExtractAudioStep(FfmpegClient ffmpeg) {
        this.ffmpeg = ffmpeg;
    }

    @Override
    public String name() {
        return "extract-audio";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        return ctx.ops().hasArtifact(TaskArtifact.AUDIO);
    }

    @Override
    public void run(TaskContext ctx) {
        ctx.checkCancelled();
        String source = ctx.ops().artifactPath(TaskArtifact.SOURCE);
        if (source == null) {
            throw new com.vid2note.common.exception.BizException("缺少音视频源文件");
        }
        Path out = Path.of(ctx.getTask().getFileDir()).resolve("audio.m4a");
        ctx.ops().progress(56, "抽取音轨…");
        ffmpeg.extractAudio(Path.of(source), out);
        ctx.ops().addArtifact(TaskArtifact.AUDIO, out.toString());
        ctx.ops().progress(60, "音轨抽取完成");
    }
}
