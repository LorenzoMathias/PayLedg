package com.payledger.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payledger.AbstractIntegrationTest;
import com.payledger.domain.entity.IdempotencyKey;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.dto.DepositRequest;
import com.payledger.dto.TransferRequest;
import com.payledger.dto.WithdrawRequest;
import com.payledger.repository.AccountRepository;
import com.payledger.repository.IdempotencyKeyRepository;
import com.payledger.repository.LedgerEntryRepository;
import com.payledger.service.IdempotencyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class IdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanUp() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entries, transactions, idempotency_keys, accounts CASCADE");
    }

    @Test
    void shouldReturn400ProblemDetailWhenIdempotencyKeyHeaderIsMissingOrBlank() throws Exception {
        UUID accountId = createAccount("Maria Silva", "10101010101");
        String depositJson = objectMapper.writeValueAsString(
                new DepositRequest(accountId, new BigDecimal("100.00"), "No header")
        );

        // Missing header
        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(depositJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:missing-idempotency-key")))
                .andExpect(jsonPath("$.status", is(400)))
                .andExpect(jsonPath("$.timestamp", notNullValue()));

        // Blank header
        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(depositJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:missing-idempotency-key")))
                .andExpect(jsonPath("$.status", is(400)));

        // Reverse without header
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", UUID.randomUUID()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:missing-idempotency-key")));

        assertThat(accountRepository.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void shouldReplaySavedResponseWithoutDuplicatingBalanceOrLedgerEntries() throws Exception {
        UUID accountId = createAccount("Pedro Costa", "20202020202");
        String idemKey = "deposit-replay-" + UUID.randomUUID();
        String payload = objectMapper.writeValueAsString(
                new DepositRequest(accountId, new BigDecimal("250.00"), "Salary")
        );

        MvcResult firstResult = mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount", is(250.0)))
                .andReturn();

        MvcResult secondResult = mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount", is(250.0)))
                .andReturn();

        UUID firstTxId = extractId(firstResult);
        UUID secondTxId = extractId(secondResult);

        assertThat(secondTxId).isEqualTo(firstTxId);
        assertThat(accountRepository.findById(accountId).orElseThrow().getBalance()).isEqualByComparingTo("250.00");
        assertThat(ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountId)).hasSize(1);

        IdempotencyKey savedKey = idempotencyKeyRepository.findById(idemKey).orElseThrow();
        assertThat(savedKey.getHttpStatus()).isEqualTo(201);
        assertThat(savedKey.getRequestHash()).hasSize(64);
        assertThat(savedKey.getExpiresAt()).isAfter(savedKey.getCreatedAt());
    }

    @Test
    void shouldReturn422ConflictWhenReusingKeyWithDifferentPayloadOrDifferentReverseTarget() throws Exception {
        UUID accountA = createAccount("Lucas Rocha", "30303030303");
        UUID accountB = createAccount("Julia Lima", "40404040404");

        // 1. Deposit with key K1 and amount 100.00
        String depositKey = "conflict-dep-" + UUID.randomUUID();
        MvcResult dep1Result = mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, depositKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountA, new BigDecimal("100.00"), "First")
                        )))
                .andExpect(status().isCreated())
                .andReturn();
        UUID dep1Id = extractId(dep1Result);

        // Reuse K1 with amount 200.00 -> 422 Idempotency Conflict
        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, depositKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountA, new BigDecimal("200.00"), "First")
                        )))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:idempotency-conflict")))
                .andExpect(jsonPath("$.status", is(422)));

        // Reuse K1 on a different endpoint (/withdraw) -> 422 Idempotency Conflict
        mockMvc.perform(post("/api/v1/transactions/withdraw")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, depositKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new WithdrawRequest(accountA, new BigDecimal("100.00"), "First")
                        )))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:idempotency-conflict")));

        // 2. Second deposit to test /reverse URL {id} inclusion in hash
        MvcResult dep2Result = mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "dep2-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountB, new BigDecimal("50.00"), "Second")
                        )))
                .andExpect(status().isCreated())
                .andReturn();
        UUID dep2Id = extractId(dep2Result);

        String reverseKey = "rev-key-" + UUID.randomUUID();
        MvcResult revResult = mockMvc.perform(post("/api/v1/transactions/{id}/reverse", dep1Id)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, reverseKey))
                .andExpect(status().isCreated())
                .andReturn();

        // Replay reverse on same dep1Id + same reverseKey -> 201 with same reversal ID
        MvcResult revReplay = mockMvc.perform(post("/api/v1/transactions/{id}/reverse", dep1Id)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, reverseKey))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(extractId(revReplay)).isEqualTo(extractId(revResult));

        // Reuse reverseKey on different transaction dep2Id -> 422 Idempotency Conflict
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", dep2Id)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, reverseKey))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:idempotency-conflict")));

        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
        assertThat(accountRepository.findById(accountB).orElseThrow().getBalance()).isEqualByComparingTo("50.00");
    }

    @Test
    void shouldProcessConcurrentRequestsWithSameIdempotencyKeyOnlyOnce() throws Exception {
        UUID accountA = createAccount("Concurrent User A", "50505050505");
        UUID accountB = createAccount("Concurrent User B", "60606060606");

        // Seed account A with 500.00
        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "seed-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountA, new BigDecimal("500.00"), "Seed")
                        )))
                .andExpect(status().isCreated());

        int threads = 5;
        String sharedKey = "concurrent-transfer-" + UUID.randomUUID();
        String transferJson = objectMapper.writeValueAsString(
                new TransferRequest(accountA, accountB, new BigDecimal("100.00"), "Concurrent transfer")
        );

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/transactions/transfer")
                                .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, sharedKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(transferJson))
                        .andReturn();
            }));
        }

        ready.await();
        start.countDown();

        Set<UUID> returnedTxIds = new HashSet<>();
        for (Future<MvcResult> future : futures) {
            MvcResult result = future.get();
            assertThat(result.getResponse().getStatus()).isEqualTo(201);
            returnedTxIds.add(extractId(result));
        }
        executor.shutdown();

        // All 5 concurrent requests must converge to the exact same transaction ID, and transfer 100.00 ONCE
        assertThat(returnedTxIds).hasSize(1);
        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("400.00");
        assertThat(accountRepository.findById(accountB).orElseThrow().getBalance()).isEqualByComparingTo("100.00");
        assertThat(ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountB)).hasSize(1);
    }

    private UUID createAccount(String ownerName, String document) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest(ownerName, document))))
                .andExpect(status().isCreated())
                .andReturn();
        return extractId(result);
    }

    private UUID extractId(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(node.get("id").asText());
    }
}
