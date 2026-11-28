package com.supplyguard.documents;

import org.springframework.http.HttpStatus;

final class DocumentFailure extends RuntimeException {
    final HttpStatus status;
    final String code;

    DocumentFailure(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
}
