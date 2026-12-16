package com.vid2note.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TemplateReq(
        @NotBlank @Size(max = 32) String name,
        @NotBlank @Size(max = 8000) String content) {
}
