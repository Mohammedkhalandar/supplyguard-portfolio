package com.supplyguard.operations;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import java.net.http.HttpClient;
import java.time.Duration;

@Configuration(proxyBeanMethods=false)
class EmailConfiguration {
    @Bean
    @ConditionalOnProperty(prefix="supplyguard.email",name="enabled",havingValue="true")
    @ConditionalOnProperty(prefix="supplyguard.email",name="provider",havingValue="resend",matchIfMissing=true)
    EmailDeliveryProvider resendEmailDeliveryProvider(
        RestClient.Builder builder,
        @Value("${supplyguard.email.api-key:}") String apiKey,
        @Value("${supplyguard.email.from:}") String from,
        @Value("${supplyguard.email.webhook-secret:}") String webhookSecret,
        @Value("${supplyguard.email.suppression-key:}") String suppressionKey) {
        if(apiKey==null||apiKey.isBlank())
            throw new IllegalStateException("SUPPLYGUARD_EMAIL_API_KEY is required when external email is enabled.");
        if(from==null||from.isBlank())
            throw new IllegalStateException("SUPPLYGUARD_EMAIL_FROM is required when external email is enabled.");
        if(webhookSecret==null||!webhookSecret.startsWith("whsec_"))
            throw new IllegalStateException("SUPPLYGUARD_EMAIL_WEBHOOK_SECRET is required when external email is enabled.");
        if(suppressionKey==null||suppressionKey.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<32)
            throw new IllegalStateException("SUPPLYGUARD_EMAIL_SUPPRESSION_KEY must contain at least 32 bytes when external email is enabled.");
        var http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build();
        var requests=new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(10));
        return new ResendEmailDeliveryProvider(builder.baseUrl("https://api.resend.com").requestFactory(requests).build(),apiKey);
    }
}
