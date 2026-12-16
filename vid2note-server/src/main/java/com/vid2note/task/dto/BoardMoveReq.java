package com.vid2note.task.dto;

/**
 * 工作台卡片移动意图（序号权威在服务端）。
 *
 * ★2026-12-08 重构：由「绝对下标 index」改为「相对锚点 anchorType/anchorId/anchorSide」。
 *
 * **为什么必须改**：原实现前端只发 `index = 把卡片移到该层第几位`，而前端的「第几位」是在
 * **当前可见序列**里数的（受状态/平台/难度/时长/可商用/归档/订阅作者等筛选影响），
 * 服务端的规范序列（boardCanonical）却是**全量未过滤集合**——两边下标空间不同，同一 index
 * 指向完全不同的位置。实测：前端只能看到 10 张未分组卡，服务端规范序列有 23 张，
 * 把卡拖到可见序列第 3 位，服务端就插到全量序列第 3 位（实际落在另一张卡旁边），
 * 表现为「拖到 A 位置却落到 B / 顺序整体乱套 / 刷新后回退」。
 *
 * **新语义**：只描述「相对谁」，不描述「第几位」。
 *   - anchorSide=before → 插到 anchor 卡之前；anchor 缺失 = 放到该层最前
 *   - anchorSide=after  → 插到 anchor 卡之后；anchor 缺失 = 放到该层最后
 * 锚点是卡片引用（group/task + id），与可见集合的疏密无关；服务端在自己的规范序列里
 * 找到锚点、把卡插到它旁边，可见性过滤不同也不会错位。
 * 锚点卡若已不在该层（被删/被移走），服务端自动回退到旧 index 口径并记录日志。
 */
public record BoardMoveReq(
        Long layerGroupId,
        String type,
        Long id,
        // —— 新口径（优先）：相对锚点 ——
        String anchorType,
        Long anchorId,
        // anchorSide: "before" = 插到锚点之前；"after" = 插到锚点之后
        String anchorSide,
        // —— 旧口径（兼容存量前端/其他调用方）：绝对下标 ——
        Integer index
) {
}