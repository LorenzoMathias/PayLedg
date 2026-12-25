package com.payledger.controller;

import com.payledger.dto.DepositRequest;
import com.payledger.dto.ReverseTransactionRequest;
import com.payledger.dto.TransactionResponse;
import com.payledger.dto.TransferRequest;
import com.payledger.dto.WithdrawRequest;
import com.payledger.service.IdempotencyService;
import com.payledger.service.TransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transactions")
@RequiredArgsConstructor
@Tag(name = "Transactions", description = "Transactional financial operations and ledger recording")
public class TransactionController {

    private final TransactionService transactionService;
    private final IdempotencyService idempotencyService;

    @PostMapping("/deposit")
    @Operation(summary = "Deposit funds", description = "Credits an active account and records a CREDIT ledger entry. Requires Idempotency-Key header.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Deposit completed"),
            @ApiResponse(responseCode = "400", description = "Invalid request payload or missing Idempotency-Key",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Account not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "422", description = "Account is blocked or Idempotency-Key payload conflict",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    public ResponseEntity<TransactionResponse> deposit(
            @Parameter(name = IdempotencyService.IDEMPOTENCY_KEY_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Unique idempotency key for safe retries", example = "dep-2026-0001")
            @RequestHeader(value = IdempotencyService.IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody DepositRequest request
    ) {
        Map<String, Object> canonicalPayload = new LinkedHashMap<>();
        canonicalPayload.put("accountId", request.accountId());
        canonicalPayload.put("amount", normalizeAmount(request.amount()));
        canonicalPayload.put("description", trimToNull(request.description()));

        return idempotencyService.execute(
                idempotencyKey,
                "POST:/api/v1/transactions/deposit",
                canonicalPayload,
                HttpStatus.CREATED,
                TransactionResponse.class,
                () -> transactionService.deposit(request)
        );
    }

    @PostMapping("/withdraw")
    @Operation(summary = "Withdraw funds", description = "Debits an active account after validating sufficient balance and records a DEBIT ledger entry. Requires Idempotency-Key header.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Withdrawal completed"),
            @ApiResponse(responseCode = "400", description = "Invalid request payload or missing Idempotency-Key",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Account not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "422", description = "Insufficient balance, account blocked, or Idempotency-Key payload conflict",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    public ResponseEntity<TransactionResponse> withdraw(
            @Parameter(name = IdempotencyService.IDEMPOTENCY_KEY_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Unique idempotency key for safe retries", example = "wdr-2026-0001")
            @RequestHeader(value = IdempotencyService.IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody WithdrawRequest request
    ) {
        Map<String, Object> canonicalPayload = new LinkedHashMap<>();
        canonicalPayload.put("accountId", request.accountId());
        canonicalPayload.put("amount", normalizeAmount(request.amount()));
        canonicalPayload.put("description", trimToNull(request.description()));

        return idempotencyService.execute(
                idempotencyKey,
                "POST:/api/v1/transactions/withdraw",
                canonicalPayload,
                HttpStatus.CREATED,
                TransactionResponse.class,
                () -> transactionService.withdraw(request)
        );
    }

    @PostMapping("/transfer")
    @Operation(summary = "Transfer between accounts", description = "Transfers funds between two distinct active accounts using deterministic UUID lock ordering. Requires Idempotency-Key header.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Transfer completed"),
            @ApiResponse(responseCode = "400", description = "Invalid request payload or missing Idempotency-Key",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Source or target account not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "422", description = "Same account transfer, insufficient balance, blocked account, or Idempotency-Key payload conflict",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    public ResponseEntity<TransactionResponse> transfer(
            @Parameter(name = IdempotencyService.IDEMPOTENCY_KEY_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Unique idempotency key for safe retries", example = "trf-2026-0001")
            @RequestHeader(value = IdempotencyService.IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request
    ) {
        Map<String, Object> canonicalPayload = new LinkedHashMap<>();
        canonicalPayload.put("sourceAccountId", request.sourceAccountId());
        canonicalPayload.put("targetAccountId", request.targetAccountId());
        canonicalPayload.put("amount", normalizeAmount(request.amount()));
        canonicalPayload.put("description", trimToNull(request.description()));

        return idempotencyService.execute(
                idempotencyKey,
                "POST:/api/v1/transactions/transfer",
                canonicalPayload,
                HttpStatus.CREATED,
                TransactionResponse.class,
                () -> transactionService.transfer(request)
        );
    }

    @PostMapping("/{id}/reverse")
    @Operation(summary = "Reverse a transaction", description = "Creates a REVERSAL transaction and inverse ledger entries without mutating the original transaction. Requires Idempotency-Key header.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Transaction reversed"),
            @ApiResponse(responseCode = "400", description = "Invalid transaction ID, payload, or missing Idempotency-Key",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Transaction not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "409", description = "Transaction already reversed",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "422", description = "Reversal not allowed, insufficient balance, blocked account, or Idempotency-Key payload conflict",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    public ResponseEntity<TransactionResponse> reverse(
            @Parameter(name = IdempotencyService.IDEMPOTENCY_KEY_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Unique idempotency key for safe retries", example = "rev-2026-0001")
            @RequestHeader(value = IdempotencyService.IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) ReverseTransactionRequest request
    ) {
        Map<String, Object> canonicalPayload = new LinkedHashMap<>();
        canonicalPayload.put("transactionId", id);
        canonicalPayload.put("description", request != null ? trimToNull(request.description()) : null);

        return idempotencyService.execute(
                idempotencyKey,
                "POST:/api/v1/transactions/{id}/reverse",
                canonicalPayload,
                HttpStatus.CREATED,
                TransactionResponse.class,
                () -> transactionService.reverse(id, request)
        );
    }

    private String normalizeAmount(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
