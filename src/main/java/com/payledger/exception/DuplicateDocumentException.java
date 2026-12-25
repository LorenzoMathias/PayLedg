package com.payledger.exception;

public class DuplicateDocumentException extends RuntimeException {

    public DuplicateDocumentException(String document) {
        super("An account already exists for document: " + document);
    }
}
