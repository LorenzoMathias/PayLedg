package com.payledger.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payledger.AbstractIntegrationTest;
import com.payledger.domain.entity.Account;
import com.payledger.domain.entity.LedgerEntry;
import com.payledger.domain.enums.AccountStatus;
import com.payledger.domain.enums.LedgerEntryType;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.dto.DepositRequest;
import com.payledger.dto.ReverseTransactionRequest;
import com.payledger.dto.TransferRequest;
import com.payledger.dto.WithdrawRequest;
import com.payledger.repository.AccountRepository;
import com.payledger.repository.LedgerEntryRepository;
import com.payledger.repository.TransactionRepository;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TransactionControllerIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanUp() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entries, transactions, idempotency_keys, accounts CASCADE");
    }

    @Test
    void shouldProcessDepositWithdrawalAndTransferWithAccurateBalancesAndLedger() throws Exception {
        UUID accountA = createAccount("Alice Silva", "11111111111");
        UUID accountB = createAccount("Bruno Souza", "22222222222");

        // 1. Deposit 500.00 into Account A
        UUID depositId = performDeposit(accountA, "500.00", "Salary");

        // 2. Withdraw 125.50 from Account A -> expected balance 374.50
        UUID withdrawId = performWithdraw(accountA, "125.50", "Groceries");

        // 3. Transfer 200.00 from Account A to Account B -> A=174.50, B=200.00
        MvcResult transferResult = mockMvc.perform(post("/api/v1/transactions/transfer")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransferRequest(accountA, accountB, new BigDecimal("200.00"), "Rent")
                        )))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", notNullValue()))
                .andExpect(jsonPath("$.type", is("TRANSFER")))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andExpect(jsonPath("$.amount", is(200.0)))
                .andExpect(jsonPath("$.sourceAccountId", is(accountA.toString())))
                .andExpect(jsonPath("$.targetAccountId", is(accountB.toString())))
                .andExpect(jsonPath("$.referenceTransactionId", nullValue()))
                .andExpect(jsonPath("$.description", is("Rent")))
                .andReturn();

        UUID transferId = extractId(transferResult);

        // Verify final account balances via API
        mockMvc.perform(get("/api/v1/accounts/{id}", accountA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance", is(174.5)));

        mockMvc.perform(get("/api/v1/accounts/{id}", accountB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance", is(200.0)));

        // Verify immutable ledger_entries for each transaction
        List<LedgerEntry> depositEntries = ledgerEntryRepository.findByTransactionIdOrderByCreatedAtAsc(depositId);
        assertThat(depositEntries).hasSize(1);
        assertThat(depositEntries.get(0).getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(depositEntries.get(0).getAmount()).isEqualByComparingTo("500.00");
        assertThat(depositEntries.get(0).getBalanceAfter()).isEqualByComparingTo("500.00");

        List<LedgerEntry> withdrawEntries = ledgerEntryRepository.findByTransactionIdOrderByCreatedAtAsc(withdrawId);
        assertThat(withdrawEntries).hasSize(1);
        assertThat(withdrawEntries.get(0).getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(withdrawEntries.get(0).getAmount()).isEqualByComparingTo("125.50");
        assertThat(withdrawEntries.get(0).getBalanceAfter()).isEqualByComparingTo("374.50");

        List<LedgerEntry> transferEntries = ledgerEntryRepository.findByTransactionIdOrderByCreatedAtAsc(transferId);
        assertThat(transferEntries).hasSize(2);
        assertThat(transferEntries)
                .anySatisfy(e -> {
                    assertThat(e.getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
                    assertThat(e.getAmount()).isEqualByComparingTo("200.00");
                    assertThat(e.getBalanceAfter()).isEqualByComparingTo("174.50");
                })
                .anySatisfy(e -> {
                    assertThat(e.getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
                    assertThat(e.getAmount()).isEqualByComparingTo("200.00");
                    assertThat(e.getBalanceAfter()).isEqualByComparingTo("200.00");
                });
    }

    @Test
    void shouldReverseTransferDepositAndWithdrawalAndPreventDuplicateOrReversalOfReversal() throws Exception {
        UUID accountA = createAccount("Carla Mendes", "33333333333");
        UUID accountB = createAccount("Diego Alves", "44444444444");

        UUID depositId = performDeposit(accountA, "300.00", "Initial funding");
        UUID withdrawId = performWithdraw(accountA, "50.00", "ATM");
        // Balance A = 250.00

        MvcResult transferResult = mockMvc.perform(post("/api/v1/transactions/transfer")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransferRequest(accountA, accountB, new BigDecimal("100.00"), "Split bill")
                        )))
                .andExpect(status().isCreated())
                .andReturn();
        UUID transferId = extractId(transferResult);
        // Balance A = 150.00, B = 100.00

        // Reverse TRANSFER -> A = 250.00, B = 0.00
        MvcResult reversalResult = mockMvc.perform(post("/api/v1/transactions/{id}/reverse", transferId)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ReverseTransactionRequest("Wrong recipient"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type", is("REVERSAL")))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andExpect(jsonPath("$.amount", is(100.0)))
                .andExpect(jsonPath("$.sourceAccountId", is(accountB.toString())))
                .andExpect(jsonPath("$.targetAccountId", is(accountA.toString())))
                .andExpect(jsonPath("$.referenceTransactionId", is(transferId.toString())))
                .andExpect(jsonPath("$.description", is("Wrong recipient")))
                .andReturn();
        UUID reversalId = extractId(reversalResult);

        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("250.00");
        assertThat(accountRepository.findById(accountB).orElseThrow().getBalance()).isEqualByComparingTo("0.00");

        // Verify original transfer still untouched + 2 inverse ledger entries on reversal
        assertThat(transactionRepository.findById(transferId)).isPresent();
        List<LedgerEntry> reversalEntries = ledgerEntryRepository.findByTransactionIdOrderByCreatedAtAsc(reversalId);
        assertThat(reversalEntries).hasSize(2);
        assertThat(reversalEntries)
                .anySatisfy(e -> {
                    assertThat(e.getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
                    assertThat(e.getBalanceAfter()).isEqualByComparingTo("0.00");
                })
                .anySatisfy(e -> {
                    assertThat(e.getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
                    assertThat(e.getBalanceAfter()).isEqualByComparingTo("250.00");
                });

        // Duplicate reversal of the same transfer (with a new Idempotency-Key) -> 409 Conflict
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", transferId)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:transaction-already-reversed")))
                .andExpect(jsonPath("$.status", is(409)));

        // Reversing a REVERSAL transaction -> 422 Unprocessable Entity
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", reversalId)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:invalid-transaction-operation")))
                .andExpect(jsonPath("$.status", is(422)));

        // Reverse WITHDRAWAL -> A = 300.00
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", withdrawId)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type", is("REVERSAL")))
                .andExpect(jsonPath("$.referenceTransactionId", is(withdrawId.toString())));
        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("300.00");

        // Reverse DEPOSIT -> A = 0.00
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", depositId)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type", is("REVERSAL")))
                .andExpect(jsonPath("$.referenceTransactionId", is(depositId.toString())));
        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
    }

    @Test
    void shouldReturn422WhenReversingTransferAndRecipientHasInsufficientBalance() throws Exception {
        UUID accountA = createAccount("Eva Rocha", "55555555555");
        UUID accountB = createAccount("Fabio Nunes", "66666666666");

        performDeposit(accountA, "100.00", "Deposit");
        MvcResult transferResult = mockMvc.perform(post("/api/v1/transactions/transfer")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransferRequest(accountA, accountB, new BigDecimal("100.00"), "Transfer")
                        )))
                .andExpect(status().isCreated())
                .andReturn();
        UUID transferId = extractId(transferResult);

        // Account B spends 40.00, leaving only 60.00
        performWithdraw(accountB, "40.00", "Spend");

        // Reversing the 100.00 transfer must fail with 422 Insufficient Balance
        mockMvc.perform(post("/api/v1/transactions/{id}/reverse", transferId)
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:insufficient-balance")))
                .andExpect(jsonPath("$.status", is(422)));

        assertThat(accountRepository.findById(accountA).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
        assertThat(accountRepository.findById(accountB).orElseThrow().getBalance()).isEqualByComparingTo("60.00");
    }

    @Test
    void shouldReturn422ProblemDetailForInsufficientBalanceSameAccountAndBlockedAccount() throws Exception {
        UUID accountA = createAccount("Gabriela Dias", "77777777777");
        UUID accountB = createAccount("Henrique Melo", "88888888888");
        performDeposit(accountA, "50.00", "Seed");

        // Insufficient balance on withdraw -> 422
        mockMvc.perform(post("/api/v1/transactions/withdraw")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new WithdrawRequest(accountA, new BigDecimal("50.01"), "Too much")
                        )))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:insufficient-balance")))
                .andExpect(jsonPath("$.status", is(422)));

        // Same account transfer -> 422
        mockMvc.perform(post("/api/v1/transactions/transfer")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransferRequest(accountA, accountA, new BigDecimal("10.00"), "Self")
                        )))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:same-account-transfer")))
                .andExpect(jsonPath("$.status", is(422)));

        // Block account B and attempt deposit -> 422
        Account blocked = accountRepository.findById(accountB).orElseThrow();
        blocked.setStatus(AccountStatus.BLOCKED);
        accountRepository.save(blocked);

        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountB, new BigDecimal("10.00"), "To blocked")
                        )))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:account-blocked")))
                .andExpect(jsonPath("$.status", is(422)));

        // Non-positive amount -> 400 Validation Failed
        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountA, new BigDecimal("0.00"), "Zero")
                        )))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:validation-error")))
                .andExpect(jsonPath("$.errors.amount", notNullValue()));
    }

    private UUID createAccount(String ownerName, String document) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest(ownerName, document))))
                .andExpect(status().isCreated())
                .andReturn();
        return extractId(result);
    }

    private UUID performDeposit(UUID accountId, String amount, String description) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountId, new BigDecimal(amount), description)
                        )))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type", is("DEPOSIT")))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andReturn();
        return extractId(result);
    }

    private UUID performWithdraw(UUID accountId, String amount, String description) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/transactions/withdraw")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, newKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new WithdrawRequest(accountId, new BigDecimal(amount), description)
                        )))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type", is("WITHDRAWAL")))
                .andExpect(jsonPath("$.status", is("COMPLETED")))
                .andReturn();
        return extractId(result);
    }

    private UUID extractId(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(node.get("id").asText());
    }

    private String newKey() {
        return "key-" + UUID.randomUUID();
    }
}
