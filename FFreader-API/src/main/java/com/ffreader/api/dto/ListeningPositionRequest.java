package com.ffreader.api.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;

public record ListeningPositionRequest(
        @Min(1) int chapter,
        @PositiveOrZero double positionSeconds,
        @DecimalMin("0.25") @DecimalMax("4.0") Double playbackRate
) {
}
