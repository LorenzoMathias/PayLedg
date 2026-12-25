package com.payledger.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "Payload to transfer funds between two distinct accounts")
public record TransferRequest(
        @Schema(description = "Source account identifier")
        @NotNull(message = "Source account ID is required")
        UUID sourceAccountId,

        @Schema(description = "Target account identifier")
        @NotNull(message = "Target account ID is required")
        UUID targetAccountId,

        @Schema(description = "Transfer amount (must be greater than 0)", example = "75.50")
        @NotNull(message = "Amount is required")
        @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
        @Digits(integer = 17, fraction = 2, message = "Amount must have at most 17 integer digits and 2 decimal places")
        BigDecimal amount,

        @Schema(description = "Optional transaction description", example = "Rent payment")
        @Size(max = 500, message = "Description must be at most 500 characters")
        String description
) {
}
