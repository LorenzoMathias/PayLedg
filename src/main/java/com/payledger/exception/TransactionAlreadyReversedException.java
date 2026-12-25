package com.payledger.exception;

import java.util.UUID;

public class TransactionAlreadyReversedException extends RuntimeException {

    public TransactionAlreadyReversedException(UUID transactionId) {
        super("Transaction has already been reversed: " + transactionId);
    }
}
