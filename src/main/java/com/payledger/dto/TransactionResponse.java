package com.payledger.dto;

import com.payledger.domain.entity.Transaction;
import com.payledger.domain.enums.TransactionStatus;
import com.payledger.domain.enums.TransactionType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Completed financial transaction details")
public record TransactionResponse(
        @Schema(description = "Unique transaction identifier")
        UUID id,

        @Schema(description = "Transaction type", example = "TRANSFER")
        TransactionType type,

        @Schema(description = "Transaction status", example = "COMPLETED")
        TransactionStatus status,

        @Schema(description = "Transaction monetary amount", example = "100.00")
        BigDecimal amount,

        @Schema(description = "Debited source account ID (null for deposits)")
        UUID sourceAccountId,

        @Schema(description = "Credited target account ID (null for withdrawals)")
        UUID targetAccountId,

        @Schema(description = "Original transaction ID referenced by a reversal")
        UUID referenceTransactionId,

        @Schema(description = "Transaction description")
        String description,

        @Schema(description = "Creation timestamp (UTC)")
        Instant createdAt
) {

    public static TransactionResponse from(Transaction transaction) {
        return new TransactionResponse(
                transaction.getId(),
                transaction.getType(),
                transaction.getStatus(),
                transaction.getAmount(),
                transaction.getSourceAccount() != null ? transaction.getSourceAccount().getId() : null,
                transaction.getTargetAccount() != null ? transaction.getTargetAccount().getId() : null,
                transaction.getReferenceTransaction() != null ? transaction.getReferenceTransaction().getId() : null,
                transaction.getDescription(),
                transaction.getCreatedAt()
        );
    }
}
