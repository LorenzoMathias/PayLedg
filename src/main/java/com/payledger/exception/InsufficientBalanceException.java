package com.payledger.exception;

import java.math.BigDecimal;
import java.util.UUID;

public class InsufficientBalanceException extends RuntimeException {

    public InsufficientBalanceException(UUID accountId, BigDecimal requestedAmount) {
        super("Insufficient balance in account " + accountId + " for amount " + requestedAmount);
    }
}
