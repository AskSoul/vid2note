package com.vid2note.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vid2note.task.TaskArtifact;
import com.vid2note.task.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 步骤5：思维导图（F7）：Java 端把总结 Markdown 解析为树 JSON，供 markmap-view 直接渲染。
 */
@Component
@Order(50)
public class MindmapStep implements PipelineStep {

    private static final Logger log = LoggerFactory.getLogger(MindmapStep.class);

    private final ObjectMapper om;

    public MindmapStep(ObjectMapper om) {
        this.om = om;
    }

    @Override
    public String name() {
        return "mindmap";
    }

    @Override
    public boolean skip(TaskContext ctx) {
        // 总结被跳过（未配置 LLM / 仅文稿）时同样跳过导图
        return ctx.ops().hasArtifact(TaskArtifact.MAP)
                || !ctx.ops().hasArtifact(TaskArtifact.SUMMARY);
    }

    @Override
    public void run(TaskContext ctx) throws IOException {
        ctx.checkCancelled();
        ctx.ops().status(TaskStatus.MINDMAPPING, 97, "生成思维导图…");

        String md = Files.readString(Path.of(ctx.ops().artifactPath(TaskArtifact.SUMMARY)));
        MindmapParser.Node tree = MindmapParser.parse(md, ctx.getTask().getTitle());
        Path out = Path.of(ctx.getTask().getFileDir()).resolve("map.json");
        com.vid2note.common.util.AtomicFiles.writeString(out, om.writeValueAsString(tree));
        ctx.ops().addArtifact(TaskArtifact.MAP, out.toString());
        ctx.ops().progress(99, "思维导图完成");
        log.info("导图完成: taskId={}", ctx.taskId());
    }
}
