package com.payledger.service;

import com.payledger.domain.entity.Account;
import com.payledger.domain.entity.LedgerEntry;
import com.payledger.domain.entity.Transaction;
import com.payledger.domain.enums.LedgerEntryType;
import com.payledger.dto.StatementPageResponse;
import com.payledger.exception.AccountNotFoundException;
import com.payledger.exception.InvalidDateRangeException;
import com.payledger.repository.AccountRepository;
import com.payledger.repository.LedgerEntryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StatementServiceTest {

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @InjectMocks
    private StatementService statementService;

    @Test
    void shouldReturnPaginatedStatementWithoutDateFilters() {
        UUID accountId = UUID.randomUUID();
        UUID txId = UUID.randomUUID();
        Instant now = Instant.now();

        LedgerEntry entry = LedgerEntry.builder()
                .id(UUID.randomUUID())
                .transaction(Transaction.builder().id(txId).build())
                .account(Account.builder().id(accountId).build())
                .entryType(LedgerEntryType.CREDIT)
                .amount(new BigDecimal("100.00"))
                .balanceAfter(new BigDecimal("100.00"))
                .createdAt(now)
                .build();

        PageRequest pageable = PageRequest.of(0, 10);
        when(accountRepository.existsById(accountId)).thenReturn(true);
        when(ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountId, pageable))
                .thenReturn(new PageImpl<>(List.of(entry), pageable, 1));

        StatementPageResponse result = statementService.getStatement(accountId, null, null, 0, 10);

        assertThat(result.accountId()).isEqualTo(accountId);
        assertThat(result.content()).hasSize(1);
        assertThat(result.content().get(0).transactionId()).isEqualTo(txId);
        assertThat(result.content().get(0).entryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(result.content().get(0).balanceAfter()).isEqualByComparingTo("100.00");
        assertThat(result.totalElements()).isEqualTo(1);
        assertThat(result.totalPages()).isEqualTo(1);
        assertThat(result.first()).isTrue();
        assertThat(result.last()).isTrue();
    }

    @Test
    void shouldUseBetweenQueryWhenBothFromAndToProvided() {
        UUID accountId = UUID.randomUUID();
        Instant from = Instant.parse("2026-01-01T00:00:00Z");
        Instant to = Instant.parse("2026-12-31T23:59:59Z");
        PageRequest pageable = PageRequest.of(0, 20);

        when(accountRepository.existsById(accountId)).thenReturn(true);
        when(ledgerEntryRepository.findByAccountIdAndCreatedAtBetweenOrderByCreatedAtDesc(accountId, from, to, pageable))
                .thenReturn(new PageImpl<>(List.of(), pageable, 0));

        StatementPageResponse result = statementService.getStatement(accountId, from, to, 0, 20);

        assertThat(result.content()).isEmpty();
        verify(ledgerEntryRepository).findByAccountIdAndCreatedAtBetweenOrderByCreatedAtDesc(accountId, from, to, pageable);
    }

    @Test
    void shouldThrowAccountNotFoundExceptionWhenAccountDoesNotExist() {
        UUID accountId = UUID.randomUUID();
        when(accountRepository.existsById(accountId)).thenReturn(false);

        assertThatThrownBy(() -> statementService.getStatement(accountId, null, null, 0, 20))
                .isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void shouldThrowInvalidDateRangeExceptionWhenFromIsAfterTo() {
        UUID accountId = UUID.randomUUID();
        Instant from = Instant.parse("2026-12-31T00:00:00Z");
        Instant to = Instant.parse("2026-01-01T00:00:00Z");

        assertThatThrownBy(() -> statementService.getStatement(accountId, from, to, 0, 20))
                .isInstanceOf(InvalidDateRangeException.class);
    }
}
