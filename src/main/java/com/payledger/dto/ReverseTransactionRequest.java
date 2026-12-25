package com.payledger.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

@Schema(description = "Optional payload for transaction reversal")
public record ReverseTransactionRequest(
        @Schema(description = "Optional reason/description for the reversal", example = "Customer requested refund")
        @Size(max = 500, message = "Description must be at most 500 characters")
        String description
) {
}
