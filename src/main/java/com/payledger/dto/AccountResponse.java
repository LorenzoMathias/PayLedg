package com.payledger.dto;

import com.payledger.domain.entity.Account;
import com.payledger.domain.enums.AccountStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Account details and current balance")
public record AccountResponse(
        @Schema(description = "Unique account identifier")
        UUID id,

        @Schema(description = "Account holder full name", example = "Maria Silva")
        String ownerName,

        @Schema(description = "Account holder CPF/CNPJ", example = "12345678901")
        String document,

        @Schema(description = "Current account balance", example = "0.00")
        BigDecimal balance,

        @Schema(description = "Current account status", example = "ACTIVE")
        AccountStatus status,

        @Schema(description = "Account creation timestamp (UTC)")
        Instant createdAt,

        @Schema(description = "Last update timestamp (UTC)")
        Instant updatedAt
) {

    public static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getOwnerName(),
                account.getDocument(),
                account.getBalance(),
                account.getStatus(),
                account.getCreatedAt(),
                account.getUpdatedAt()
        );
    }
}
