package com.payledger.dto;

import com.payledger.domain.entity.LedgerEntry;
import com.payledger.domain.enums.LedgerEntryType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Single immutable ledger entry in an account statement")
public record StatementEntryResponse(
        @Schema(description = "Ledger entry identifier")
        UUID id,

        @Schema(description = "Associated transaction identifier")
        UUID transactionId,

        @Schema(description = "Entry direction", example = "CREDIT")
        LedgerEntryType entryType,

        @Schema(description = "Entry amount", example = "150.00")
        BigDecimal amount,

        @Schema(description = "Account balance immediately after this entry", example = "450.00")
        BigDecimal balanceAfter,

        @Schema(description = "Entry creation timestamp (UTC)")
        Instant createdAt
) {

    public static StatementEntryResponse from(LedgerEntry entry) {
        return new StatementEntryResponse(
                entry.getId(),
                entry.getTransaction().getId(),
                entry.getEntryType(),
                entry.getAmount(),
                entry.getBalanceAfter(),
                entry.getCreatedAt()
        );
    }
}
