package com.ffreader.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record ReadingPositionRequest(
        @NotNull @Min(1) Integer chapter,
        @NotNull @Min(0) Integer paragraph,
        @NotNull @DecimalMin("0.0") @DecimalMax("1.0") Double progress) {
}
