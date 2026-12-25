package com.payledger.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.payledger.domain.entity.IdempotencyKey;
import com.payledger.exception.IdempotencyConflictException;
import com.payledger.exception.MissingIdempotencyKeyException;
import com.payledger.repository.IdempotencyKeyRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

@Service
public class IdempotencyService {

    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final int MAX_KEY_LENGTH = 255;
    private static final Duration KEY_TTL = Duration.ofHours(24);

    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;

    public IdempotencyService(
            IdempotencyKeyRepository idempotencyKeyRepository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper
    ) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    public <T> ResponseEntity<T> execute(
            String rawKey,
            String operationScope,
            Object canonicalPayload,
            HttpStatus successStatus,
            Class<T> responseType,
            Supplier<T> action
    ) {
        String key = validateKey(rawKey);
        String requestHash = computeRequestHash(operationScope, canonicalPayload);
        Instant now = Instant.now();

        Optional<IdempotencyKey> existing = idempotencyKeyRepository.findById(key);
        if (existing.isPresent()) {
            IdempotencyKey record = existing.get();
            if (record.getExpiresAt().isAfter(now)) {
                return resolveExistingRecord(record, requestHash, responseType);
            }
            transactionTemplate.executeWithoutResult(status -> idempotencyKeyRepository.deleteExpiredByKey(key, now));
        }

        try {
            return transactionTemplate.execute(status -> {
                T result = action.get();
                String responseBody = serializeBody(result);
                Instant createdAt = Instant.now();

                idempotencyKeyRepository.saveAndFlush(IdempotencyKey.builder()
                        .key(key)
                        .requestHash(requestHash)
                        .httpStatus(successStatus.value())
                        .responseBody(responseBody)
                        .createdAt(createdAt)
                        .expiresAt(createdAt.plus(KEY_TTL))
                        .build());

                return ResponseEntity.status(successStatus).body(result);
            });
        } catch (DataIntegrityViolationException ex) {
            // Concurrent request with the same Idempotency-Key committed first;
            // the inner transaction has been rolled back, so replay or reject cleanly.
            return idempotencyKeyRepository.findById(key)
                    .map(record -> resolveExistingRecord(record, requestHash, responseType))
                    .orElseThrow(() -> ex);
        }
    }

    String validateKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new MissingIdempotencyKeyException(
                    "Header '" + IDEMPOTENCY_KEY_HEADER + "' is required and must not be blank."
            );
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > MAX_KEY_LENGTH) {
            throw new MissingIdempotencyKeyException(
                    "Header '" + IDEMPOTENCY_KEY_HEADER + "' must be at most " + MAX_KEY_LENGTH + " characters."
            );
        }
        return trimmed;
    }

    String computeRequestHash(String operationScope, Object canonicalPayload) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("operation", operationScope);
        envelope.put("payload", canonicalPayload);
        try {
            String canonicalJson = canonicalMapper.writeValueAsString(envelope);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to compute idempotency request hash", e);
        }
    }

    private <T> ResponseEntity<T> resolveExistingRecord(
            IdempotencyKey record,
            String requestHash,
            Class<T> responseType
    ) {
        if (!record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key '" + record.getKey() + "' was already used with a different request payload."
            );
        }
        T cachedBody = deserializeBody(record.getResponseBody(), responseType);
        return ResponseEntity.status(record.getHttpStatus()).body(cachedBody);
    }

    private String serializeBody(Object body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize idempotency response body", e);
        }
    }

    private <T> T deserializeBody(String json, Class<T> responseType) {
        try {
            return objectMapper.readValue(json, responseType);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize cached idempotency response body", e);
        }
    }
}
