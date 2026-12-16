package com.vid2note.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateProfileReq(@NotBlank @Size(max = 32) String nickname) {
}
