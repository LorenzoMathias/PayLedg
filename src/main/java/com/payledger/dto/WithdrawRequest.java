package com.payledger.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "Payload to withdraw funds from an account")
public record WithdrawRequest(
        @Schema(description = "Source account identifier")
        @NotNull(message = "Account ID is required")
        UUID accountId,

        @Schema(description = "Withdrawal amount (must be greater than 0)", example = "50.00")
        @NotNull(message = "Amount is required")
        @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
        @Digits(integer = 17, fraction = 2, message = "Amount must have at most 17 integer digits and 2 decimal places")
        BigDecimal amount,

        @Schema(description = "Optional transaction description", example = "ATM withdrawal")
        @Size(max = 500, message = "Description must be at most 500 characters")
        String description
) {
}
