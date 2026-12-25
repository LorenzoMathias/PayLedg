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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    private static final UUID SMALLER_UUID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID LARGER_UUID = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @InjectMocks
    private TransactionService transactionService;

    @Test
    void shouldDepositFundsAndRecordCreditLedgerEntry() {
        Account account = activeAccount(SMALLER_UUID, "100.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(account));
        stubTransactionSave();

        TransactionResponse response = transactionService.deposit(
                new DepositRequest(SMALLER_UUID, new BigDecimal("50.25"), "Payroll")
        );

        assertThat(account.getBalance()).isEqualByComparingTo("150.25");
        assertThat(response.type()).isEqualTo(TransactionType.DEPOSIT);
        assertThat(response.status()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(response.amount()).isEqualByComparingTo("50.25");
        assertThat(response.sourceAccountId()).isNull();
        assertThat(response.targetAccountId()).isEqualTo(SMALLER_UUID);
        assertThat(response.description()).isEqualTo("Payroll");

        ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository).save(ledgerCaptor.capture());
        LedgerEntry entry = ledgerCaptor.getValue();
        assertThat(entry.getAccount()).isSameAs(account);
        assertThat(entry.getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(entry.getAmount()).isEqualByComparingTo("50.25");
        assertThat(entry.getBalanceAfter()).isEqualByComparingTo("150.25");
    }

    @Test
    void shouldThrowAccountBlockedExceptionOnDepositWhenAccountIsBlocked() {
        Account blocked = blockedAccount(SMALLER_UUID, "100.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(blocked));

        assertThatThrownBy(() -> transactionService.deposit(
                new DepositRequest(SMALLER_UUID, new BigDecimal("10.00"), null)
        )).isInstanceOf(AccountBlockedException.class);

        verify(transactionRepository, never()).save(any());
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void shouldThrowAccountNotFoundExceptionOnDepositWhenAccountDoesNotExist() {
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transactionService.deposit(
                new DepositRequest(SMALLER_UUID, new BigDecimal("10.00"), null)
        )).isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void shouldWithdrawFundsAndRecordDebitLedgerEntry() {
        Account account = activeAccount(SMALLER_UUID, "200.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(account));
        stubTransactionSave();

        TransactionResponse response = transactionService.withdraw(
                new WithdrawRequest(SMALLER_UUID, new BigDecimal("75.50"), "Cash out")
        );

        assertThat(account.getBalance()).isEqualByComparingTo("124.50");
        assertThat(response.type()).isEqualTo(TransactionType.WITHDRAWAL);
        assertThat(response.status()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(response.sourceAccountId()).isEqualTo(SMALLER_UUID);
        assertThat(response.targetAccountId()).isNull();

        ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository).save(ledgerCaptor.capture());
        LedgerEntry entry = ledgerCaptor.getValue();
        assertThat(entry.getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(entry.getAmount()).isEqualByComparingTo("75.50");
        assertThat(entry.getBalanceAfter()).isEqualByComparingTo("124.50");
    }

    @Test
    void shouldThrowInsufficientBalanceExceptionOnWithdraw() {
        Account account = activeAccount(SMALLER_UUID, "40.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> transactionService.withdraw(
                new WithdrawRequest(SMALLER_UUID, new BigDecimal("40.01"), null)
        )).isInstanceOf(InsufficientBalanceException.class);

        assertThat(account.getBalance()).isEqualByComparingTo("40.00");
        verify(transactionRepository, never()).save(any());
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void shouldTransferAndAcquireLocksInDeterministicUuidOrderWhenSourceIsGreaterThanTarget() {
        Account source = activeAccount(LARGER_UUID, "300.00");
        Account target = activeAccount(SMALLER_UUID, "50.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(target));
        when(accountRepository.findByIdForUpdate(LARGER_UUID)).thenReturn(Optional.of(source));
        stubTransactionSave();

        TransactionResponse response = transactionService.transfer(
                new TransferRequest(LARGER_UUID, SMALLER_UUID, new BigDecimal("120.00"), "Invoice")
        );

        // Must lock SMALLER_UUID strictly before LARGER_UUID even though source is LARGER_UUID
        InOrder inOrder = inOrder(accountRepository);
        inOrder.verify(accountRepository).findByIdForUpdate(SMALLER_UUID);
        inOrder.verify(accountRepository).findByIdForUpdate(LARGER_UUID);

        assertThat(source.getBalance()).isEqualByComparingTo("180.00");
        assertThat(target.getBalance()).isEqualByComparingTo("170.00");
        assertThat(response.type()).isEqualTo(TransactionType.TRANSFER);
        assertThat(response.sourceAccountId()).isEqualTo(LARGER_UUID);
        assertThat(response.targetAccountId()).isEqualTo(SMALLER_UUID);

        ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(2)).save(ledgerCaptor.capture());
        List<LedgerEntry> entries = ledgerCaptor.getAllValues();

        assertThat(entries.get(0).getAccount()).isSameAs(source);
        assertThat(entries.get(0).getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(entries.get(0).getBalanceAfter()).isEqualByComparingTo("180.00");

        assertThat(entries.get(1).getAccount()).isSameAs(target);
        assertThat(entries.get(1).getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(entries.get(1).getBalanceAfter()).isEqualByComparingTo("170.00");
    }

    @Test
    void shouldThrowSameAccountTransferExceptionWhenSourceEqualsTarget() {
        assertThatThrownBy(() -> transactionService.transfer(
                new TransferRequest(SMALLER_UUID, SMALLER_UUID, new BigDecimal("10.00"), null)
        )).isInstanceOf(SameAccountTransferException.class);

        verify(accountRepository, never()).findByIdForUpdate(any());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void shouldThrowInsufficientBalanceExceptionOnTransfer() {
        Account source = activeAccount(SMALLER_UUID, "25.00");
        Account target = activeAccount(LARGER_UUID, "10.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(source));
        when(accountRepository.findByIdForUpdate(LARGER_UUID)).thenReturn(Optional.of(target));

        assertThatThrownBy(() -> transactionService.transfer(
                new TransferRequest(SMALLER_UUID, LARGER_UUID, new BigDecimal("50.00"), null)
        )).isInstanceOf(InsufficientBalanceException.class);

        verify(transactionRepository, never()).save(any());
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void shouldThrowAccountBlockedExceptionWhenTargetAccountIsBlockedOnTransfer() {
        Account source = activeAccount(SMALLER_UUID, "100.00");
        Account target = blockedAccount(LARGER_UUID, "0.00");
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(source));
        when(accountRepository.findByIdForUpdate(LARGER_UUID)).thenReturn(Optional.of(target));

        assertThatThrownBy(() -> transactionService.transfer(
                new TransferRequest(SMALLER_UUID, LARGER_UUID, new BigDecimal("20.00"), null)
        )).isInstanceOf(AccountBlockedException.class);

        verify(transactionRepository, never()).save(any());
    }

    @Test
    void shouldReverseTransferAndLockAccountsInDeterministicOrder() {
        Account originalSource = activeAccount(SMALLER_UUID, "100.00");
        Account originalTarget = activeAccount(LARGER_UUID, "200.00");
        UUID originalTxId = UUID.randomUUID();

        Transaction originalTx = Transaction.builder()
                .id(originalTxId)
                .type(TransactionType.TRANSFER)
                .status(TransactionStatus.COMPLETED)
                .amount(new BigDecimal("80.00"))
                .sourceAccount(originalSource)
                .targetAccount(originalTarget)
                .createdAt(Instant.now())
                .build();

        when(transactionRepository.findByIdForUpdate(originalTxId)).thenReturn(Optional.of(originalTx));
        when(transactionRepository.existsByReferenceTransactionIdAndType(originalTxId, TransactionType.REVERSAL))
                .thenReturn(false);
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(originalSource));
        when(accountRepository.findByIdForUpdate(LARGER_UUID)).thenReturn(Optional.of(originalTarget));
        stubTransactionSave();

        TransactionResponse reversal = transactionService.reverse(
                originalTxId, new ReverseTransactionRequest("Refund")
        );

        // Even though money returns from LARGER_UUID -> SMALLER_UUID, locks must still be SMALLER_UUID then LARGER_UUID
        InOrder inOrder = inOrder(accountRepository);
        inOrder.verify(accountRepository).findByIdForUpdate(SMALLER_UUID);
        inOrder.verify(accountRepository).findByIdForUpdate(LARGER_UUID);

        assertThat(originalTarget.getBalance()).isEqualByComparingTo("120.00");
        assertThat(originalSource.getBalance()).isEqualByComparingTo("180.00");
        assertThat(reversal.type()).isEqualTo(TransactionType.REVERSAL);
        assertThat(reversal.referenceTransactionId()).isEqualTo(originalTxId);
        assertThat(reversal.sourceAccountId()).isEqualTo(LARGER_UUID);
        assertThat(reversal.targetAccountId()).isEqualTo(SMALLER_UUID);
        assertThat(reversal.description()).isEqualTo("Refund");

        ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
        verify(ledgerEntryRepository, times(2)).save(ledgerCaptor.capture());
        List<LedgerEntry> entries = ledgerCaptor.getAllValues();

        assertThat(entries.get(0).getAccount()).isSameAs(originalTarget);
        assertThat(entries.get(0).getEntryType()).isEqualTo(LedgerEntryType.DEBIT);
        assertThat(entries.get(0).getBalanceAfter()).isEqualByComparingTo("120.00");

        assertThat(entries.get(1).getAccount()).isSameAs(originalSource);
        assertThat(entries.get(1).getEntryType()).isEqualTo(LedgerEntryType.CREDIT);
        assertThat(entries.get(1).getBalanceAfter()).isEqualByComparingTo("180.00");
    }

    @Test
    void shouldThrowTransactionAlreadyReversedExceptionWhenReversingTwice() {
        UUID originalTxId = UUID.randomUUID();
        Transaction originalTx = Transaction.builder()
                .id(originalTxId)
                .type(TransactionType.DEPOSIT)
                .status(TransactionStatus.COMPLETED)
                .amount(new BigDecimal("50.00"))
                .targetAccount(activeAccount(SMALLER_UUID, "50.00"))
                .build();

        when(transactionRepository.findByIdForUpdate(originalTxId)).thenReturn(Optional.of(originalTx));
        when(transactionRepository.existsByReferenceTransactionIdAndType(originalTxId, TransactionType.REVERSAL))
                .thenReturn(true);

        assertThatThrownBy(() -> transactionService.reverse(originalTxId, null))
                .isInstanceOf(TransactionAlreadyReversedException.class);

        verify(accountRepository, never()).findByIdForUpdate(any());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void shouldThrowInvalidTransactionOperationExceptionWhenReversingAReversal() {
        UUID reversalTxId = UUID.randomUUID();
        Transaction reversalTx = Transaction.builder()
                .id(reversalTxId)
                .type(TransactionType.REVERSAL)
                .status(TransactionStatus.COMPLETED)
                .amount(new BigDecimal("50.00"))
                .build();

        when(transactionRepository.findByIdForUpdate(reversalTxId)).thenReturn(Optional.of(reversalTx));

        assertThatThrownBy(() -> transactionService.reverse(reversalTxId, null))
                .isInstanceOf(InvalidTransactionOperationException.class);

        verify(accountRepository, never()).findByIdForUpdate(any());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void shouldThrowInsufficientBalanceExceptionWhenReversingDepositWithoutEnoughFunds() {
        Account account = activeAccount(SMALLER_UUID, "20.00");
        UUID depositId = UUID.randomUUID();
        Transaction depositTx = Transaction.builder()
                .id(depositId)
                .type(TransactionType.DEPOSIT)
                .status(TransactionStatus.COMPLETED)
                .amount(new BigDecimal("50.00"))
                .targetAccount(account)
                .build();

        when(transactionRepository.findByIdForUpdate(depositId)).thenReturn(Optional.of(depositTx));
        when(transactionRepository.existsByReferenceTransactionIdAndType(depositId, TransactionType.REVERSAL))
                .thenReturn(false);
        when(accountRepository.findByIdForUpdate(SMALLER_UUID)).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> transactionService.reverse(depositId, null))
                .isInstanceOf(InsufficientBalanceException.class);

        verify(transactionRepository, never()).save(any());
        verify(ledgerEntryRepository, never()).save(any());
    }

    @Test
    void shouldThrowTransactionNotFoundExceptionWhenTransactionDoesNotExist() {
        UUID missingId = UUID.randomUUID();
        when(transactionRepository.findByIdForUpdate(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transactionService.reverse(missingId, null))
                .isInstanceOf(TransactionNotFoundException.class);
    }

    private void stubTransactionSave() {
        when(transactionRepository.save(any(Transaction.class))).thenAnswer(invocation -> {
            Transaction tx = invocation.getArgument(0);
            return Transaction.builder()
                    .id(tx.getId() != null ? tx.getId() : UUID.randomUUID())
                    .type(tx.getType())
                    .status(tx.getStatus())
                    .amount(tx.getAmount())
                    .sourceAccount(tx.getSourceAccount())
                    .targetAccount(tx.getTargetAccount())
                    .referenceTransaction(tx.getReferenceTransaction())
                    .description(tx.getDescription())
                    .createdAt(tx.getCreatedAt() != null ? tx.getCreatedAt() : Instant.now())
                    .build();
        });
    }

    private Account activeAccount(UUID id, String balance) {
        return Account.builder()
                .id(id)
                .ownerName("Test User")
                .document("12345678901")
                .balance(new BigDecimal(balance))
                .status(AccountStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private Account blockedAccount(UUID id, String balance) {
        return Account.builder()
                .id(id)
                .ownerName("Blocked User")
                .document("98765432100")
                .balance(new BigDecimal(balance))
                .status(AccountStatus.BLOCKED)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }
}
