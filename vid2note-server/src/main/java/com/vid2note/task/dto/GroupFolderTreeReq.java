package com.vid2note.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 文件夹批量建组+归位（2026-11-08 文件夹上传）：上传副本页签整文件夹上传完成后调用。
 * 每个文件夹路径映射一个分组、子文件夹映射子分组（路径段以 / 分隔）；
 * 任务归入其所在文件夹对应的分组（组内顺序=taskIds 顺序）。
 */
public record GroupFolderTreeReq(
        /** 顶层文件夹分组的父层：null=工作台顶层；组页内上传传当前分组 id（文件夹挂为它的子分组） */
        Long rootParentId,
        @NotEmpty List<FolderItem> items) {

    public record FolderItem(@NotBlank String path, List<Long> taskIds) {
    }
}
