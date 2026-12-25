package com.payledger.service;

import com.payledger.domain.entity.LedgerEntry;
import com.payledger.dto.StatementEntryResponse;
import com.payledger.dto.StatementPageResponse;
import com.payledger.exception.AccountNotFoundException;
import com.payledger.exception.InvalidDateRangeException;
import com.payledger.repository.AccountRepository;
import com.payledger.repository.LedgerEntryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class StatementService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AccountRepository accountRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    @Transactional(readOnly = true)
    public StatementPageResponse getStatement(UUID accountId, Instant from, Instant to, int page, int size) {
        if (page < 0) {
            throw new InvalidDateRangeException("Parameter 'page' must be greater than or equal to 0.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidDateRangeException("Parameter 'size' must be between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidDateRangeException("Parameter 'from' must be before or equal to 'to'.");
        }

        if (!accountRepository.existsById(accountId)) {
            throw new AccountNotFoundException(accountId);
        }

        Pageable pageable = PageRequest.of(page, size);
        Page<LedgerEntry> entries = queryLedgerEntries(accountId, from, to, pageable);

        return StatementPageResponse.from(accountId, entries.map(StatementEntryResponse::from));
    }

    private Page<LedgerEntry> queryLedgerEntries(UUID accountId, Instant from, Instant to, Pageable pageable) {
        if (from != null && to != null) {
            return ledgerEntryRepository.findByAccountIdAndCreatedAtBetweenOrderByCreatedAtDesc(
                    accountId, from, to, pageable
            );
        }
        if (from != null) {
            return ledgerEntryRepository.findByAccountIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                    accountId, from, pageable
            );
        }
        if (to != null) {
            return ledgerEntryRepository.findByAccountIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(
                    accountId, to, pageable
            );
        }
        return ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(accountId, pageable);
    }
}
