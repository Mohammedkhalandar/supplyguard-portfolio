package com.supplyguard.operations;

interface EmailDeliveryProvider {
    String send(EmailMessage message, String idempotencyKey);
}