package com.payledger.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payledger.domain.enums.AccountStatus;
import com.payledger.dto.AccountResponse;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.exception.AccountNotFoundException;
import com.payledger.exception.DuplicateDocumentException;
import com.payledger.exception.GlobalExceptionHandler;
import com.payledger.service.AccountService;
import com.payledger.service.StatementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountController.class)
@Import(GlobalExceptionHandler.class)
class AccountControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private AccountService accountService;

    @MockitoBean
    private StatementService statementService;

    @Test
    void shouldCreateAccountAndReturn201WithLocationHeader() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        AccountResponse response = new AccountResponse(
                id, "Maria Silva", "12345678901", new BigDecimal("0.00"), AccountStatus.ACTIVE, now, now
        );

        when(accountService.createAccount(any(CreateAccountRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest("Maria Silva", "12345678901"))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", endsWith("/api/v1/accounts/" + id)))
                .andExpect(jsonPath("$.id", is(id.toString())))
                .andExpect(jsonPath("$.ownerName", is("Maria Silva")))
                .andExpect(jsonPath("$.document", is("12345678901")))
                .andExpect(jsonPath("$.balance", is(0.00)))
                .andExpect(jsonPath("$.status", is("ACTIVE")));
    }

    @Test
    void shouldReturn400ProblemDetailWhenRequestPayloadIsInvalid() throws Exception {
        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest("", "123"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:validation-error")))
                .andExpect(jsonPath("$.title", is("Validation Failed")))
                .andExpect(jsonPath("$.status", is(400)))
                .andExpect(jsonPath("$.errors.ownerName", notNullValue()))
                .andExpect(jsonPath("$.errors.document", notNullValue()))
                .andExpect(jsonPath("$.timestamp", notNullValue()));
    }

    @Test
    void shouldReturn409ProblemDetailWhenDocumentIsDuplicated() throws Exception {
        when(accountService.createAccount(any(CreateAccountRequest.class)))
                .thenThrow(new DuplicateDocumentException("12345678901"));

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateAccountRequest("Maria Silva", "12345678901"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:duplicate-document")))
                .andExpect(jsonPath("$.title", is("Duplicate Document")))
                .andExpect(jsonPath("$.status", is(409)))
                .andExpect(jsonPath("$.detail", containsString("12345678901")));
    }

    @Test
    void shouldReturn200WhenGettingExistingAccount() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        AccountResponse response = new AccountResponse(
                id, "Joao Souza", "12345678000199", new BigDecimal("250.75"), AccountStatus.ACTIVE, now, now
        );

        when(accountService.getAccountById(id)).thenReturn(response);

        mockMvc.perform(get("/api/v1/accounts/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(id.toString())))
                .andExpect(jsonPath("$.ownerName", is("Joao Souza")))
                .andExpect(jsonPath("$.document", is("12345678000199")))
                .andExpect(jsonPath("$.balance", is(250.75)))
                .andExpect(jsonPath("$.status", is("ACTIVE")));
    }

    @Test
    void shouldReturn404ProblemDetailWhenAccountNotFound() throws Exception {
        UUID id = UUID.randomUUID();
        when(accountService.getAccountById(id)).thenThrow(new AccountNotFoundException(id));

        mockMvc.perform(get("/api/v1/accounts/{id}", id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:account-not-found")))
                .andExpect(jsonPath("$.title", is("Account Not Found")))
                .andExpect(jsonPath("$.status", is(404)))
                .andExpect(jsonPath("$.detail", containsString(id.toString())));
    }

    @Test
    void shouldReturn400ProblemDetailWhenUuidIsMalformed() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/invalid-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type", is("urn:payledger:error:invalid-parameter")))
                .andExpect(jsonPath("$.status", is(400)));
    }
}
