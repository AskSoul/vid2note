package com.vid2note.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 重命名分组 */
public record GroupReq(
        @NotBlank @Size(max = 32) String name) {
}
