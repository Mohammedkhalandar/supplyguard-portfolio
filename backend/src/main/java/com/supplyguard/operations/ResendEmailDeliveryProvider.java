package com.supplyguard.operations;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

final class ResendEmailDeliveryProvider implements EmailDeliveryProvider {
    private final RestClient client;
    private final String apiKey;

    ResendEmailDeliveryProvider(RestClient client,String apiKey) {
        this.client=client;
        if(apiKey==null||apiKey.isBlank()) throw new IllegalArgumentException("Email API key is required when external delivery is enabled.");
        this.apiKey=apiKey;
    }

    @Override
    public String send(EmailMessage message,String idempotencyKey) {
        try {
            var response=client.post().uri("/emails")
                .header(HttpHeaders.AUTHORIZATION,"Bearer "+apiKey)
                .header("Idempotency-Key",idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new Request(message.from(),message.to(),message.subject(),message.html(),message.text()))
                .retrieve().body(Response.class);
            if(response==null||response.id()==null||response.id().isBlank())
                throw new EmailProviderException(true,"INVALID_PROVIDER_RESPONSE");
            return response.id();
        } catch(RestClientResponseException error) {
            int status=error.getStatusCode().value();
            throw new EmailProviderException(status==409||status==429||status>=500,"HTTP_"+status);
        } catch(ResourceAccessException error) {
            throw new EmailProviderException(true,"NETWORK_ERROR");
        }
    }

    private record Request(String from,java.util.List<String> to,String subject,String html,String text) {}
    private record Response(String id) {}
}