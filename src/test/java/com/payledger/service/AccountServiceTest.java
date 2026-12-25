package com.payledger.service;

import com.payledger.domain.entity.Account;
import com.payledger.domain.enums.AccountStatus;
import com.payledger.dto.AccountResponse;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.exception.AccountNotFoundException;
import com.payledger.exception.DuplicateDocumentException;
import com.payledger.repository.AccountRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @InjectMocks
    private AccountService accountService;

    @Test
    void shouldCreateAccountWithZeroBalanceAndActiveStatus() {
        CreateAccountRequest request = new CreateAccountRequest("  Maria Silva  ", "12345678901");
        UUID generatedId = UUID.randomUUID();
        Instant now = Instant.now();

        when(accountRepository.existsByDocument("12345678901")).thenReturn(false);
        when(accountRepository.save(any(Account.class))).thenAnswer(invocation -> {
            Account toSave = invocation.getArgument(0);
            toSave.setId(generatedId);
            toSave.setCreatedAt(now);
            toSave.setUpdatedAt(now);
            return toSave;
        });

        AccountResponse response = accountService.createAccount(request);

        ArgumentCaptor<Account> accountCaptor = ArgumentCaptor.forClass(Account.class);
        verify(accountRepository).save(accountCaptor.capture());

        Account savedArg = accountCaptor.getValue();
        assertThat(savedArg.getOwnerName()).isEqualTo("Maria Silva");
        assertThat(savedArg.getDocument()).isEqualTo("12345678901");
        assertThat(savedArg.getBalance()).isEqualByComparingTo("0.00");
        assertThat(savedArg.getStatus()).isEqualTo(AccountStatus.ACTIVE);

        assertThat(response.id()).isEqualTo(generatedId);
        assertThat(response.ownerName()).isEqualTo("Maria Silva");
        assertThat(response.document()).isEqualTo("12345678901");
        assertThat(response.balance()).isEqualByComparingTo("0.00");
        assertThat(response.status()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void shouldThrowDuplicateDocumentExceptionWhenDocumentAlreadyExists() {
        CreateAccountRequest request = new CreateAccountRequest("Joao Souza", "12345678901");
        when(accountRepository.existsByDocument("12345678901")).thenReturn(true);

        assertThatThrownBy(() -> accountService.createAccount(request))
                .isInstanceOf(DuplicateDocumentException.class)
                .hasMessageContaining("12345678901");

        verify(accountRepository, never()).save(any());
    }

    @Test
    void shouldReturnAccountWhenFoundById() {
        UUID accountId = UUID.randomUUID();
        Instant now = Instant.now();
        Account account = Account.builder()
                .id(accountId)
                .ownerName("Ana Costa")
                .document("98765432100")
                .balance(new BigDecimal("150.50"))
                .status(AccountStatus.ACTIVE)
                .createdAt(now)
                .updatedAt(now)
                .build();

        when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));

        AccountResponse response = accountService.getAccountById(accountId);

        assertThat(response.id()).isEqualTo(accountId);
        assertThat(response.ownerName()).isEqualTo("Ana Costa");
        assertThat(response.document()).isEqualTo("98765432100");
        assertThat(response.balance()).isEqualByComparingTo("150.50");
        assertThat(response.status()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void shouldThrowAccountNotFoundExceptionWhenAccountDoesNotExist() {
        UUID missingId = UUID.randomUUID();
        when(accountRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.getAccountById(missingId))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining(missingId.toString());
    }
}
