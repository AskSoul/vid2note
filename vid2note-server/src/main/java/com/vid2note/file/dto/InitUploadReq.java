package com.vid2note.file.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record InitUploadReq(
        @NotBlank @Size(max = 255) String filename,
        @NotNull @Min(1) long size,
        @NotNull @Min(1) @Max(1024) int totalParts) {
}
