package com.payledger.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payledger.AbstractIntegrationTest;
import com.payledger.domain.entity.LedgerEntry;
import com.payledger.domain.enums.LedgerEntryType;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.dto.DepositRequest;
import com.payledger.dto.TransferRequest;
import com.payledger.dto.WithdrawRequest;
import com.payledger.repository.AccountRepository;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ConcurrencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanUp() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entries, transactions, idempotency_keys, accounts CASCADE");
    }

    @Test
    void shouldPreventNegativeBalanceUnderConcurrentWithdrawals() throws Exception {
        UUID accountId = createAccount("Concurrent Withdrawals", "91111111111");
        deposit(accountId, "100.00");

        int totalRequests = 10;
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(totalRequests)) {
            for (int i = 0; i < totalRequests; i++) {
                String idempotencyKey = "concurrent-wdr-" + i + "-" + UUID.randomUUID();
                String payload = objectMapper.writeValueAsString(
                        new WithdrawRequest(accountId, new BigDecimal("20.00"), "Concurrent withdrawal #" + i)
                );

                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mockMvc.perform(post("/api/v1/transactions/withdraw")
                                    .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int succeeded = 0;
            int insufficientBalance = 0;
            for (Future<Integer> future : futures) {
                int httpStatus = future.get(30, TimeUnit.SECONDS);
                if (httpStatus == 201) {
                    succeeded++;
                } else if (httpStatus == 422) {
                    insufficientBalance++;
                } else {
                    throw new AssertionError("Unexpected HTTP status during concurrent withdrawal: " + httpStatus);
                }
            }

            assertThat(succeeded).isEqualTo(5);
            assertThat(insufficientBalance).isEqualTo(5);
        }

        BigDecimal finalBalance = accountRepository.findById(accountId).orElseThrow().getBalance();
        assertThat(finalBalance).isEqualByComparingTo("0.00");

        List<LedgerEntry> entries = ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountId);
        long debitCount = entries.stream().filter(e -> e.getEntryType() == LedgerEntryType.DEBIT).count();
        long creditCount = entries.stream().filter(e -> e.getEntryType() == LedgerEntryType.CREDIT).count();

        assertThat(creditCount).isEqualTo(1);
        assertThat(debitCount).isEqualTo(5);
        assertThat(entries.get(0).getBalanceAfter()).isEqualByComparingTo("0.00");
    }

    @Test
    void shouldExecuteCrossTransfersConcurrentlyWithoutDeadlock() throws Exception {
        UUID accountA = createAccount("Deadlock Test A", "92222222222");
        UUID accountB = createAccount("Deadlock Test B", "93333333333");

        deposit(accountA, "1000.00");
        deposit(accountB, "1000.00");
        BigDecimal initialTotal = new BigDecimal("2000.00");

        int totalTransfers = 20;
        CountDownLatch ready = new CountDownLatch(totalTransfers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(totalTransfers)) {
            for (int i = 0; i < totalTransfers; i++) {
                boolean aToB = (i % 2 == 0);
                UUID source = aToB ? accountA : accountB;
                UUID target = aToB ? accountB : accountA;
                BigDecimal amount = aToB ? new BigDecimal("10.00") : new BigDecimal("15.00");
                String idempotencyKey = "cross-transfer-" + i + "-" + UUID.randomUUID();
                String payload = objectMapper.writeValueAsString(
                        new TransferRequest(source, target, amount, "Cross transfer #" + i)
                );

                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mockMvc.perform(post("/api/v1/transactions/transfer")
                                    .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<Integer> future : futures) {
                int httpStatus = future.get(30, TimeUnit.SECONDS);
                assertThat(httpStatus).isEqualTo(201);
            }
        }

        BigDecimal balanceA = accountRepository.findById(accountA).orElseThrow().getBalance();
        BigDecimal balanceB = accountRepository.findById(accountB).orElseThrow().getBalance();

        // 10 transfers A->B of 10.00 (-100) and 10 transfers B->A of 15.00 (+150) => A=1050.00, B=950.00
        assertThat(balanceA).isEqualByComparingTo("1050.00");
        assertThat(balanceB).isEqualByComparingTo("950.00");
        assertThat(balanceA.add(balanceB)).isEqualByComparingTo(initialTotal);

        // Each account has 1 initial deposit + 20 transfer entries
        assertThat(ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountA)).hasSize(21);
        assertThat(ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountB)).hasSize(21);
    }

    @Test
    void shouldAllowOnlyOneConcurrentReversalForSameTransaction() throws Exception {
        UUID accountA = createAccount("Reversal Race A", "94444444444");
        UUID accountB = createAccount("Reversal Race B", "95555555555");

        deposit(accountA, "500.00");
        UUID transferId = transfer(accountA, accountB, "200.00");

        int totalAttempts = 5;
        CountDownLatch ready = new CountDownLatch(totalAttempts);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(totalAttempts)) {
            for (int i = 0; i < totalAttempts; i++) {
                String idempotencyKey = "concurrent-rev-" + i + "-" + UUID.randomUUID();
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mockMvc.perform(post("/api/v1/transactions/{id}/reverse", transferId)
                                    .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, idempotencyKey))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int succeeded = 0;
            int conflicts = 0;
            for (Future<Integer> future : futures) {
                int httpStatus = future.get(30, TimeUnit.SECONDS);
                if (httpStatus == 201) {
                    succeeded++;
                } else if (httpStatus == 409) {
                    conflicts++;
                } else {
                    throw new AssertionError("Unexpected HTTP status during concurrent reversal: " + httpStatus);
                }
            }

            assertThat(succeeded).isEqualTo(1);
            assertThat(conflicts).isEqualTo(4);
        }

        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("500.00");
        assertThat(accountRepository.findById(accountB).orElseThrow().getBalance()).isEqualByComparingTo("0.00");

        Integer reversalCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM transactions WHERE reference_transaction_id = ? AND type = 'REVERSAL'",
                Integer.class,
                transferId
        );
        assertThat(reversalCount).isEqualTo(1);
    }

    private UUID createAccount(String ownerName, String document) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest(ownerName, document))))
                .andExpect(status().isCreated())
                .andReturn();
        return extractId(result);
    }

    private UUID deposit(UUID accountId, String amount) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "dep-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountId, new BigDecimal(amount), "Seed deposit")
                        )))
                .andExpect(status().isCreated())
                .andReturn();
        return extractId(result);
    }

    private UUID transfer(UUID sourceId, UUID targetId, String amount) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/transactions/transfer")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "trf-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransferRequest(sourceId, targetId, new BigDecimal(amount), "Seed transfer")
                        )))
                .andExpect(status().isCreated())
                .andReturn();
        return extractId(result);
    }

    private UUID extractId(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(node.get("id").asText());
    }
}
