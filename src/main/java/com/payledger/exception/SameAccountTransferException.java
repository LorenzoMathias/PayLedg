package com.payledger.exception;

import java.util.UUID;

public class SameAccountTransferException extends RuntimeException {

    public SameAccountTransferException(UUID accountId) {
        super("Source and target accounts must be different. Account id: " + accountId);
    }
}
