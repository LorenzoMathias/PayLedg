package com.payledger.exception;

public class InvalidTransactionOperationException extends RuntimeException {

    public InvalidTransactionOperationException(String message) {
        super(message);
    }
}
