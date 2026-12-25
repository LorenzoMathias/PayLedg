package com.payledger.service;

import com.payledger.domain.entity.Account;
import com.payledger.domain.entity.LedgerEntry;
import com.payledger.domain.entity.Transaction;
import com.payledger.domain.enums.AccountStatus;
import com.payledger.domain.enums.LedgerEntryType;
import com.payledger.domain.enums.TransactionStatus;
import com.payledger.domain.enums.TransactionType;
import com.payledger.dto.DepositRequest;
import com.payledger.dto.ReverseTransactionRequest;
import com.payledger.dto.TransactionResponse;
import com.payledger.dto.TransferRequest;
import com.payledger.dto.WithdrawRequest;
import com.payledger.exception.AccountBlockedException;
import com.payledger.exception.AccountNotFoundException;
import com.payledger.exception.InsufficientBalanceException;
import com.payledger.exception.InvalidTransactionOperationException;
import com.payledger.exception.SameAccountTransferException;
import com.payledger.exception.TransactionAlreadyReversedException;
import com.payledger.exception.TransactionNotFoundException;
import com.payledger.repository.AccountRepository;
import com.payledger.repository.LedgerEntryRepository;
import com.payledger.repository.TransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TransactionService {

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    @Transactional
    public TransactionResponse deposit(DepositRequest request) {
        BigDecimal amount = validateAndNormalizeAmount(request.amount());

        Account account = lockAccount(request.accountId());
        ensureActive(account);

        BigDecimal newBalance = account.getBalance().add(amount).setScale(2, RoundingMode.HALF_UP);
        account.setBalance(newBalance);
        accountRepository.save(account);

        Transaction transaction = transactionRepository.save(Transaction.builder()
                .type(TransactionType.DEPOSIT)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .targetAccount(account)
                .description(trimToNull(request.description()))
                .build());

        recordLedgerEntry(transaction, account, LedgerEntryType.CREDIT, amount, newBalance);
        return TransactionResponse.from(transaction);
    }

    @Transactional
    public TransactionResponse withdraw(WithdrawRequest request) {
        BigDecimal amount = validateAndNormalizeAmount(request.amount());

        Account account = lockAccount(request.accountId());
        ensureActive(account);
        ensureSufficientBalance(account, amount);

        BigDecimal newBalance = account.getBalance().subtract(amount).setScale(2, RoundingMode.HALF_UP);
        account.setBalance(newBalance);
        accountRepository.save(account);

        Transaction transaction = transactionRepository.save(Transaction.builder()
                .type(TransactionType.WITHDRAWAL)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .sourceAccount(account)
                .description(trimToNull(request.description()))
                .build());

        recordLedgerEntry(transaction, account, LedgerEntryType.DEBIT, amount, newBalance);
        return TransactionResponse.from(transaction);
    }

    @Transactional
    public TransactionResponse transfer(TransferRequest request) {
        UUID sourceId = request.sourceAccountId();
        UUID targetId = request.targetAccountId();

        if (sourceId.equals(targetId)) {
            throw new SameAccountTransferException(sourceId);
        }

        BigDecimal amount = validateAndNormalizeAmount(request.amount());

        AccountPair lockedAccounts = lockAccountsInDeterministicOrder(sourceId, targetId);
        Account source = lockedAccounts.source();
        Account target = lockedAccounts.target();

        ensureActive(source);
        ensureActive(target);
        ensureSufficientBalance(source, amount);

        BigDecimal sourceNewBalance = source.getBalance().subtract(amount).setScale(2, RoundingMode.HALF_UP);
        BigDecimal targetNewBalance = target.getBalance().add(amount).setScale(2, RoundingMode.HALF_UP);
        source.setBalance(sourceNewBalance);
        target.setBalance(targetNewBalance);
        accountRepository.save(source);
        accountRepository.save(target);

        Transaction transaction = transactionRepository.save(Transaction.builder()
                .type(TransactionType.TRANSFER)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .sourceAccount(source)
                .targetAccount(target)
                .description(trimToNull(request.description()))
                .build());

        recordLedgerEntry(transaction, source, LedgerEntryType.DEBIT, amount, sourceNewBalance);
        recordLedgerEntry(transaction, target, LedgerEntryType.CREDIT, amount, targetNewBalance);

        return TransactionResponse.from(transaction);
    }

    @Transactional
    public TransactionResponse reverse(UUID transactionId, ReverseTransactionRequest request) {
        Transaction original = transactionRepository.findByIdForUpdate(transactionId)
                .orElseThrow(() -> new TransactionNotFoundException(transactionId));

        if (original.getType() == TransactionType.REVERSAL) {
            throw new InvalidTransactionOperationException(
                    "Cannot reverse a transaction that is already a REVERSAL: " + transactionId
            );
        }

        if (original.getStatus() != TransactionStatus.COMPLETED) {
            throw new InvalidTransactionOperationException(
                    "Only COMPLETED transactions can be reversed: " + transactionId
            );
        }

        if (transactionRepository.existsByReferenceTransactionIdAndType(transactionId, TransactionType.REVERSAL)) {
            throw new TransactionAlreadyReversedException(transactionId);
        }

        BigDecimal amount = original.getAmount().setScale(2, RoundingMode.HALF_UP);
        String description = resolveReversalDescription(request, original);

        return switch (original.getType()) {
            case DEPOSIT -> reverseDeposit(original, amount, description);
            case WITHDRAWAL -> reverseWithdrawal(original, amount, description);
            case TRANSFER -> reverseTransfer(original, amount, description);
            case REVERSAL -> throw new InvalidTransactionOperationException(
                    "Cannot reverse a transaction that is already a REVERSAL: " + transactionId
            );
        };
    }

    private TransactionResponse reverseDeposit(Transaction original, BigDecimal amount, String description) {
        Account account = lockAccount(original.getTargetAccount().getId());
        ensureActive(account);
        ensureSufficientBalance(account, amount);

        BigDecimal newBalance = account.getBalance().subtract(amount).setScale(2, RoundingMode.HALF_UP);
        account.setBalance(newBalance);
        accountRepository.save(account);

        Transaction reversal = transactionRepository.save(Transaction.builder()
                .type(TransactionType.REVERSAL)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .sourceAccount(account)
                .referenceTransaction(original)
                .description(description)
                .build());

        recordLedgerEntry(reversal, account, LedgerEntryType.DEBIT, amount, newBalance);
        return TransactionResponse.from(reversal);
    }

    private TransactionResponse reverseWithdrawal(Transaction original, BigDecimal amount, String description) {
        Account account = lockAccount(original.getSourceAccount().getId());
        ensureActive(account);

        BigDecimal newBalance = account.getBalance().add(amount).setScale(2, RoundingMode.HALF_UP);
        account.setBalance(newBalance);
        accountRepository.save(account);

        Transaction reversal = transactionRepository.save(Transaction.builder()
                .type(TransactionType.REVERSAL)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .targetAccount(account)
                .referenceTransaction(original)
                .description(description)
                .build());

        recordLedgerEntry(reversal, account, LedgerEntryType.CREDIT, amount, newBalance);
        return TransactionResponse.from(reversal);
    }

    private TransactionResponse reverseTransfer(Transaction original, BigDecimal amount, String description) {
        UUID reversalSourceId = original.getTargetAccount().getId();
        UUID reversalTargetId = original.getSourceAccount().getId();

        AccountPair lockedAccounts = lockAccountsInDeterministicOrder(reversalSourceId, reversalTargetId);
        Account reversalSource = lockedAccounts.source();
        Account reversalTarget = lockedAccounts.target();

        ensureActive(reversalSource);
        ensureActive(reversalTarget);
        ensureSufficientBalance(reversalSource, amount);

        BigDecimal sourceNewBalance = reversalSource.getBalance().subtract(amount).setScale(2, RoundingMode.HALF_UP);
        BigDecimal targetNewBalance = reversalTarget.getBalance().add(amount).setScale(2, RoundingMode.HALF_UP);
        reversalSource.setBalance(sourceNewBalance);
        reversalTarget.setBalance(targetNewBalance);
        accountRepository.save(reversalSource);
        accountRepository.save(reversalTarget);

        Transaction reversal = transactionRepository.save(Transaction.builder()
                .type(TransactionType.REVERSAL)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .sourceAccount(reversalSource)
                .targetAccount(reversalTarget)
                .referenceTransaction(original)
                .description(description)
                .build());

        recordLedgerEntry(reversal, reversalSource, LedgerEntryType.DEBIT, amount, sourceNewBalance);
        recordLedgerEntry(reversal, reversalTarget, LedgerEntryType.CREDIT, amount, targetNewBalance);

        return TransactionResponse.from(reversal);
    }

    private Account lockAccount(UUID accountId) {
        return accountRepository.findByIdForUpdate(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    /**
     * Acquires PESSIMISTIC_WRITE locks strictly in ascending UUID string order (min before max)
     * to guarantee deadlock freedom under concurrent cross-account operations (A -> B and B -> A).
     */
    private AccountPair lockAccountsInDeterministicOrder(UUID sourceId, UUID targetId) {
        boolean sourceFirst = sourceId.toString().compareTo(targetId.toString()) < 0;
        UUID firstId = sourceFirst ? sourceId : targetId;
        UUID secondId = sourceFirst ? targetId : sourceId;

        Account first = lockAccount(firstId);
        Account second = lockAccount(secondId);

        return sourceFirst ? new AccountPair(first, second) : new AccountPair(second, first);
    }

    private void ensureActive(Account account) {
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new AccountBlockedException(account.getId());
        }
    }

    private void ensureSufficientBalance(Account account, BigDecimal amount) {
        if (account.getBalance().compareTo(amount) < 0) {
            throw new InsufficientBalanceException(account.getId(), amount);
        }
    }

    private BigDecimal validateAndNormalizeAmount(BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidTransactionOperationException("Transaction amount must be greater than zero.");
        }
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    private void recordLedgerEntry(
            Transaction transaction,
            Account account,
            LedgerEntryType entryType,
            BigDecimal amount,
            BigDecimal balanceAfter
    ) {
        ledgerEntryRepository.save(LedgerEntry.builder()
                .transaction(transaction)
                .account(account)
                .entryType(entryType)
                .amount(amount)
                .balanceAfter(balanceAfter)
                .build());
    }

    private String resolveReversalDescription(ReverseTransactionRequest request, Transaction original) {
        String custom = request != null ? trimToNull(request.description()) : null;
        return custom != null ? custom : "Reversal of transaction " + original.getId();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record AccountPair(Account source, Account target) {
    }
}
