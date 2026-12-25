package com.payledger.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payledger.AbstractIntegrationTest;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.dto.DepositRequest;
import com.payledger.dto.WithdrawRequest;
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
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class StatementControllerIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanUp() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entries, transactions, idempotency_keys, accounts CASCADE");
    }

    @Test
    void shouldReturn404WhenRequestingStatementForMissingAccount() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:account-not-found")))
                .andExpect(jsonPath("$.status", is(404)));
    }

    @Test
    void shouldReturnPaginatedStatementOrderedByCreatedAtDesc() throws Exception {
        UUID accountId = createAccount("Statement Owner", "70707070707");

        // 5 sequential entries separated slightly to guarantee strict created_at ordering
        deposit(accountId, "100.00"); // balance 100.00
        Thread.sleep(15);
        deposit(accountId, "50.00");  // balance 150.00
        Thread.sleep(15);
        withdraw(accountId, "20.00"); // balance 130.00
        Thread.sleep(15);
        deposit(accountId, "70.00");  // balance 200.00
        Thread.sleep(15);
        withdraw(accountId, "10.00"); // balance 190.00 (most recent)

        // Page 0, size 2 -> balances 190.00, 200.00
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", accountId)
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId", is(accountId.toString())))
                .andExpect(jsonPath("$.page", is(0)))
                .andExpect(jsonPath("$.size", is(2)))
                .andExpect(jsonPath("$.totalElements", is(5)))
                .andExpect(jsonPath("$.totalPages", is(3)))
                .andExpect(jsonPath("$.first", is(true)))
                .andExpect(jsonPath("$.last", is(false)))
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].entryType", is("DEBIT")))
                .andExpect(jsonPath("$.content[0].amount", is(10.0)))
                .andExpect(jsonPath("$.content[0].balanceAfter", is(190.0)))
                .andExpect(jsonPath("$.content[0].transactionId", notNullValue()))
                .andExpect(jsonPath("$.content[1].entryType", is("CREDIT")))
                .andExpect(jsonPath("$.content[1].amount", is(70.0)))
                .andExpect(jsonPath("$.content[1].balanceAfter", is(200.0)));

        // Page 2 (last), size 2 -> oldest entry (balance 100.00)
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", accountId)
                        .param("page", "2")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page", is(2)))
                .andExpect(jsonPath("$.first", is(false)))
                .andExpect(jsonPath("$.last", is(true)))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].entryType", is("CREDIT")))
                .andExpect(jsonPath("$.content[0].amount", is(100.0)))
                .andExpect(jsonPath("$.content[0].balanceAfter", is(100.0)));
    }

    @Test
    void shouldFilterStatementByDateRangeAndRejectInvalidRange() throws Exception {
        UUID accountId = createAccount("Period Filter Owner", "80808080808");

        deposit(accountId, "100.00");
        Thread.sleep(30);
        Instant afterFirst = Instant.now();
        Thread.sleep(30);

        withdraw(accountId, "25.00");
        Thread.sleep(30);
        Instant afterSecond = Instant.now();
        Thread.sleep(30);

        deposit(accountId, "40.00");

        // Filter [afterFirst, afterSecond] -> should return only the middle withdrawal (25.00)
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", accountId)
                        .param("from", afterFirst.toString())
                        .param("to", afterSecond.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].entryType", is("DEBIT")))
                .andExpect(jsonPath("$.content[0].amount", is(25.0)))
                .andExpect(jsonPath("$.content[0].balanceAfter", is(75.0)));

        // Filter only from=afterFirst -> returns middle and last (2 entries)
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", accountId)
                        .param("from", afterFirst.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content", hasSize(2)));

        // Filter only to=afterFirst -> returns only first entry (1 entry)
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", accountId)
                        .param("to", afterFirst.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].amount", is(100.0)));

        // Invalid range (from > to) -> 400 Bad Request ProblemDetail
        mockMvc.perform(get("/api/v1/accounts/{id}/statement", accountId)
                        .param("from", afterSecond.toString())
                        .param("to", afterFirst.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:invalid-date-range")))
                .andExpect(jsonPath("$.status", is(400)));
    }

    private UUID createAccount(String ownerName, String document) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest(ownerName, document))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(node.get("id").asText());
    }

    private void deposit(UUID accountId, String amount) throws Exception {
        mockMvc.perform(post("/api/v1/transactions/deposit")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "dep-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new DepositRequest(accountId, new BigDecimal(amount), "Deposit")
                        )))
                .andExpect(status().isCreated());
    }

    private void withdraw(UUID accountId, String amount) throws Exception {
        mockMvc.perform(post("/api/v1/transactions/withdraw")
                        .header(IdempotencyService.IDEMPOTENCY_KEY_HEADER, "wdr-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new WithdrawRequest(accountId, new BigDecimal(amount), "Withdraw")
                        )))
                .andExpect(status().isCreated());
    }
}
