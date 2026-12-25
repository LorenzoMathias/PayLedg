package com.payledger.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.payledger.domain.entity.IdempotencyKey;
import com.payledger.domain.enums.TransactionStatus;
import com.payledger.domain.enums.TransactionType;
import com.payledger.dto.TransactionResponse;
import com.payledger.exception.IdempotencyConflictException;
import com.payledger.exception.MissingIdempotencyKeyException;
import com.payledger.repository.IdempotencyKeyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Mock
    private TransactionTemplate transactionTemplate;

    private ObjectMapper objectMapper;
    private IdempotencyService idempotencyService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        idempotencyService = new IdempotencyService(idempotencyKeyRepository, transactionTemplate, objectMapper);

        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });
    }

    @Test
    void shouldThrowMissingIdempotencyKeyExceptionWhenNullOrBlank() {
        assertThatThrownBy(() -> idempotencyService.execute(
                null, "DEPOSIT", Map.of("a", 1), HttpStatus.CREATED, TransactionResponse.class, () -> null
        )).isInstanceOf(MissingIdempotencyKeyException.class);

        assertThatThrownBy(() -> idempotencyService.execute(
                "   ", "DEPOSIT", Map.of("a", 1), HttpStatus.CREATED, TransactionResponse.class, () -> null
        )).isInstanceOf(MissingIdempotencyKeyException.class);
    }

    @Test
    void shouldExecuteActionAndPersistIdempotencyKeyWhenNew() {
        UUID txId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        TransactionResponse expected = sampleResponse(txId, accountId, "100.00");
        Map<String, Object> payload = Map.of("accountId", accountId, "amount", "100.00");

        when(idempotencyKeyRepository.findById("idem-1")).thenReturn(Optional.empty());

        ResponseEntity<TransactionResponse> response = idempotencyService.execute(
                "idem-1", "POST:/api/v1/transactions/deposit", payload,
                HttpStatus.CREATED, TransactionResponse.class, () -> expected
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isEqualTo(expected);

        ArgumentCaptor<IdempotencyKey> captor = ArgumentCaptor.forClass(IdempotencyKey.class);
        verify(idempotencyKeyRepository).saveAndFlush(captor.capture());
        IdempotencyKey saved = captor.getValue();
        assertThat(saved.getKey()).isEqualTo("idem-1");
        assertThat(saved.getRequestHash()).hasSize(64);
        assertThat(saved.getHttpStatus()).isEqualTo(201);
        assertThat(saved.getExpiresAt()).isAfter(saved.getCreatedAt().plus(Duration.ofHours(23)));
    }

    @Test
    void shouldReplaySavedResponseWithoutExecutingActionWhenKeyAndHashMatch() throws Exception {
        UUID txId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        TransactionResponse cached = sampleResponse(txId, accountId, "50.00");
        Map<String, Object> payload = Map.of("accountId", accountId, "amount", "50.00");
        String hash = idempotencyService.computeRequestHash("POST:/api/v1/transactions/deposit", payload);

        IdempotencyKey existing = IdempotencyKey.builder()
                .key("idem-replay")
                .requestHash(hash)
                .httpStatus(201)
                .responseBody(objectMapper.writeValueAsString(cached))
                .createdAt(Instant.now().minusSeconds(60))
                .expiresAt(Instant.now().plus(Duration.ofHours(23)))
                .build();

        when(idempotencyKeyRepository.findById("idem-replay")).thenReturn(Optional.of(existing));

        AtomicInteger executions = new AtomicInteger();
        ResponseEntity<TransactionResponse> response = idempotencyService.execute(
                "idem-replay", "POST:/api/v1/transactions/deposit", payload,
                HttpStatus.CREATED, TransactionResponse.class, () -> {
                    executions.incrementAndGet();
                    return sampleResponse(UUID.randomUUID(), accountId, "50.00");
                }
        );

        assertThat(executions.get()).isZero();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().id()).isEqualTo(txId);
        verify(idempotencyKeyRepository, never()).saveAndFlush(any());
    }

    @Test
    void shouldThrowIdempotencyConflictExceptionWhenHashDiffers() throws Exception {
        UUID accountId = UUID.randomUUID();
        String originalHash = idempotencyService.computeRequestHash(
                "POST:/api/v1/transactions/deposit", Map.of("accountId", accountId, "amount", "50.00")
        );

        IdempotencyKey existing = IdempotencyKey.builder()
                .key("idem-conflict")
                .requestHash(originalHash)
                .httpStatus(201)
                .responseBody(objectMapper.writeValueAsString(sampleResponse(UUID.randomUUID(), accountId, "50.00")))
                .createdAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plus(Duration.ofHours(23)))
                .build();

        when(idempotencyKeyRepository.findById("idem-conflict")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> idempotencyService.execute(
                "idem-conflict",
                "POST:/api/v1/transactions/deposit",
                Map.of("accountId", accountId, "amount", "99.00"),
                HttpStatus.CREATED,
                TransactionResponse.class,
                () -> sampleResponse(UUID.randomUUID(), accountId, "99.00")
        )).isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void shouldReplayWinnerResponseOnConcurrentPrimaryKeyViolation() throws Exception {
        UUID txId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        TransactionResponse winner = sampleResponse(txId, accountId, "75.00");
        Map<String, Object> payload = Map.of("accountId", accountId, "amount", "75.00");
        String hash = idempotencyService.computeRequestHash("POST:/api/v1/transactions/deposit", payload);

        IdempotencyKey committedByWinner = IdempotencyKey.builder()
                .key("idem-race")
                .requestHash(hash)
                .httpStatus(201)
                .responseBody(objectMapper.writeValueAsString(winner))
                .createdAt(Instant.now())
                .expiresAt(Instant.now().plus(Duration.ofHours(24)))
                .build();

        when(idempotencyKeyRepository.findById("idem-race"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(committedByWinner));
        when(idempotencyKeyRepository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("duplicate key value violates unique constraint"));

        ResponseEntity<TransactionResponse> response = idempotencyService.execute(
                "idem-race", "POST:/api/v1/transactions/deposit", payload,
                HttpStatus.CREATED, TransactionResponse.class,
                () -> sampleResponse(UUID.randomUUID(), accountId, "75.00")
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().id()).isEqualTo(txId);
    }

    @Test
    void shouldDeleteExpiredKeyAndReExecuteAction() {
        UUID txId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        TransactionResponse fresh = sampleResponse(txId, accountId, "25.00");
        Map<String, Object> payload = Map.of("accountId", accountId, "amount", "25.00");

        IdempotencyKey expired = IdempotencyKey.builder()
                .key("idem-expired")
                .requestHash("old-hash")
                .httpStatus(201)
                .responseBody("{}")
                .createdAt(Instant.now().minus(Duration.ofHours(26)))
                .expiresAt(Instant.now().minus(Duration.ofHours(2)))
                .build();

        when(idempotencyKeyRepository.findById("idem-expired")).thenReturn(Optional.of(expired));

        ResponseEntity<TransactionResponse> response = idempotencyService.execute(
                "idem-expired", "POST:/api/v1/transactions/deposit", payload,
                HttpStatus.CREATED, TransactionResponse.class, () -> fresh
        );

        verify(transactionTemplate).executeWithoutResult(any());
        verify(idempotencyKeyRepository).saveAndFlush(any(IdempotencyKey.class));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isEqualTo(fresh);
    }

    private TransactionResponse sampleResponse(UUID txId, UUID accountId, String amount) {
        return new TransactionResponse(
                txId,
                TransactionType.DEPOSIT,
                TransactionStatus.COMPLETED,
                new BigDecimal(amount),
                null,
                accountId,
                null,
                "Test",
                Instant.now()
        );
    }
}
