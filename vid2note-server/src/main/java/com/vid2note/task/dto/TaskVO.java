package com.vid2note.task.dto;

import java.time.LocalDateTime;

public record TaskVO(
        Long id,
        Integer taskType,
        String platform,
        String sourceUrl,
        String title,
        String coverUrl,
        Double duration,
        String status,
        Integer progress,
        String stepDetail,
        String errorCode,
        String errorMsg,
        Integer retryCount,
        boolean archived,
        Long categoryId,
        Long groupId,
        Integer boardOrder,
        /** 总结模板：null=标准总结，-1=灵活总结，>0=自定义模板 id */
        Long templateId,
        /** #93：单任务级「不要总结」（true=跳过 AI 总结与导图，保留文稿/词汇） */
        Boolean skipSummary,
        /** CEFR 难度等级 A1~C2（素材难度分级，docs/07；null=非英文/未评估/样本不足） */
        String langLevel,
        /** 素材语言（2026-12-06 工作台语言筛选）：zh/en/ja/ko（LevelService 定级时 detectLang 检测并落库）；
         *  null=未检测（无文稿/老任务）。与 langLevel 的区别：lang 是纯语种，langLevel 只对英文定级。 */
        String lang,
        /** 可商用（2026-11-16）：true=CC 署名许可，false=有 license 但非 CC，null=未知/未采集（工作台/上架候选筛选依据） */
        Boolean commercialOk,
        /** AI 精判综合级（#16B 2026-11-17，上架前人工触发；null=未判；C 端展示仍用离线级 langLevel） */
        String aiLevel,
        /** 本地封面稳定签名直链（#51 2026-12-04）：fileDir/cover.jpg 存在时给出，前端优先使用；
         *  exp 按 1h 网格 → URL 不随内存 JWT 变化（不再出现「挂机后切图文全 403、刷新才恢复」） */
        String coverFileUrl,
        /** 平台封面代理稳定签名直链（#51 2026-12-04）：无本地 cover.jpg 但登记了远程 coverUrl 时给出，
         *  /cover-proxy?token=<签名>，同样 1h 网格稳定（与素材库 LibCard 口径一致） */
        String coverProxyUrl,
        /** 笔记页分组 id（2026-12-06 分组隔离）：与 groupId 独立，notes 页用这个字段做分组归属 */
        Long notesGroupId,
        /** 笔记页层内顺序（2026-12-06）：与 boardOrder 独立，notes 页自排序用 */
        Integer notesBoardOrder,
        /** 是否有本地封面（#49 2026-12-04）：本地任务抽帧成功后为 true，前端渲染 img；否则占位图标 */
        boolean hasCover,
        /** 视频创作者发布时间（2026-12-08 用户需求：工作台/频道页卡片可选择显示发布时间而非任务创建时间）。
         *  来源=applyProbe 从平台 probe 采集（publishEpoch 优先，退 uploadDate 取当日 0 点）；
         *  null=未采集（本地上传、部分站点不提供，或老任务）→ 前端回退显示 createdAt。 */
        LocalDateTime publishedAt,
        /** 难度指标原始 JSON（#16 C 组展示层 2026-12-08）：含 wpm/avgSent/fillerPct/durationMin/bands 等，
         *  前端据此算「词汇 / 语速 / 听力」三个子维度星级（"词简单听感难"可见）。null=未定级。 */
        String levelMetrics,
        /** 任务来源（2026-12-26）：manual=工作台普通任务 / channel=频道订阅生成 / collection=合集订阅生成 */
        String taskOrigin,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        /** 是否已有文稿/总结/导图产物（2026-12-28：有字幕即可打开笔记；「继续」快捷操作判定） */
        boolean hasCues,
        boolean hasSummary,
        boolean hasMap) {
}
