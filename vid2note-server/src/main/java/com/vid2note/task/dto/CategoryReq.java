package com.vid2note.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CategoryReq(
        @NotBlank @Size(max = 32) String name) {
}
