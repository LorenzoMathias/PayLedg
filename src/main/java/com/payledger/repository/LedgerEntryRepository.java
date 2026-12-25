package com.payledger.repository;

import com.payledger.domain.entity.LedgerEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    List<LedgerEntry> findByTransactionIdOrderByCreatedAtAsc(UUID transactionId);

    List<LedgerEntry> findByAccountIdOrderByCreatedAtDesc(UUID accountId);

    Page<LedgerEntry> findByAccountIdOrderByCreatedAtDesc(UUID accountId, Pageable pageable);

    Page<LedgerEntry> findByAccountIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
            UUID accountId, Instant from, Pageable pageable
    );

    Page<LedgerEntry> findByAccountIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(
            UUID accountId, Instant to, Pageable pageable
    );

    Page<LedgerEntry> findByAccountIdAndCreatedAtBetweenOrderByCreatedAtDesc(
            UUID accountId, Instant from, Instant to, Pageable pageable
    );
}
