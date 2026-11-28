package com.supplyguard.operations;

class EmailProviderException extends RuntimeException {
    private final boolean retryable;
    private final String failureCode;

    EmailProviderException(boolean retryable, String failureCode) {
        super("External email provider request failed.");
        this.retryable=retryable;
        this.failureCode=failureCode;
    }

    boolean retryable() { return retryable; }
    String failureCode() { return failureCode; }
}