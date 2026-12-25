package com.payledger.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payledger.AbstractIntegrationTest;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.repository.AccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AccountControllerIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanUp() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entries, transactions, idempotency_keys, accounts CASCADE");
    }

    @Test
    void shouldCreateAccountAndFetchById() throws Exception {
        CreateAccountRequest request = new CreateAccountRequest("Maria Silva", "12345678901");

        MvcResult createResult = mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.id", notNullValue()))
                .andExpect(jsonPath("$.ownerName", is("Maria Silva")))
                .andExpect(jsonPath("$.document", is("12345678901")))
                .andExpect(jsonPath("$.balance", is(0.0)))
                .andExpect(jsonPath("$.status", is("ACTIVE")))
                .andExpect(jsonPath("$.createdAt", notNullValue()))
                .andExpect(jsonPath("$.updatedAt", notNullValue()))
                .andReturn();

        JsonNode body = objectMapper.readTree(createResult.getResponse().getContentAsString());
        String accountId = body.get("id").asText();

        mockMvc.perform(get("/api/v1/accounts/{id}", accountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(accountId)))
                .andExpect(jsonPath("$.ownerName", is("Maria Silva")))
                .andExpect(jsonPath("$.document", is("12345678901")))
                .andExpect(jsonPath("$.balance", is(0.0)))
                .andExpect(jsonPath("$.status", is("ACTIVE")));
    }

    @Test
    void shouldReturnConflictProblemDetailWhenDocumentIsDuplicated() throws Exception {
        CreateAccountRequest request = new CreateAccountRequest("Carlos Lima", "11122233344");

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:duplicate-document")))
                .andExpect(jsonPath("$.title", is("Duplicate Document")))
                .andExpect(jsonPath("$.status", is(409)))
                .andExpect(jsonPath("$.detail", containsString("11122233344")))
                .andExpect(jsonPath("$.instance", is("/api/v1/accounts")))
                .andExpect(jsonPath("$.timestamp", notNullValue()));
    }

    @Test
    void shouldReturnBadRequestProblemDetailWhenValidationFails() throws Exception {
        CreateAccountRequest invalidRequest = new CreateAccountRequest("", "abc123");

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:validation-error")))
                .andExpect(jsonPath("$.title", is("Validation Failed")))
                .andExpect(jsonPath("$.status", is(400)))
                .andExpect(jsonPath("$.errors.ownerName", notNullValue()))
                .andExpect(jsonPath("$.errors.document", notNullValue()));
    }

    @Test
    void shouldReturnNotFoundProblemDetailWhenAccountDoesNotExist() throws Exception {
        UUID missingId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/accounts/{id}", missingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:account-not-found")))
                .andExpect(jsonPath("$.title", is("Account Not Found")))
                .andExpect(jsonPath("$.status", is(404)))
                .andExpect(jsonPath("$.detail", containsString(missingId.toString())))
                .andExpect(jsonPath("$.timestamp", notNullValue()));
    }

    @Test
    void shouldReturnBadRequestProblemDetailWhenAccountIdIsInvalidUuid() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/not-a-valid-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:invalid-parameter")))
                .andExpect(jsonPath("$.status", is(400)));
    }

    @Test
    void shouldExposeOpenApiDocumentation() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title", is("PayLedger API")))
                .andExpect(jsonPath("$.paths['/api/v1/accounts']", notNullValue()))
                .andExpect(jsonPath("$.paths['/api/v1/accounts/{id}']", notNullValue()));
    }

    @Test
    void shouldEnforceNonNegativeBalanceDatabaseConstraint() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO accounts (id, owner_name, document, balance, status) VALUES (?, ?, ?, ?, ?)",
                id, "Negative Test", "55566677788", -10.00, "ACTIVE"
        )).isInstanceOf(DataIntegrityViolationException.class);

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM accounts WHERE id = ?", Integer.class, id);
        assertThat(count).isZero();
    }
}
