package com.supplyguard.operations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ResendWebhookVerifier {
    private final String secret;
    ResendWebhookVerifier(@Value("${supplyguard.email.webhook-secret:}") String secret) { this.secret=secret; }

    boolean verify(String id,String timestamp,String signatures,byte[] body,Instant now) {
        if (secret==null || !secret.startsWith("whsec_") || id==null || id.length()>255 || timestamp==null || signatures==null) return false;
        try {
            long epoch=Long.parseLong(timestamp);
            if (Duration.between(Instant.ofEpochSecond(epoch),now).abs().compareTo(Duration.ofMinutes(5))>0) return false;
            byte[] key=Base64.getDecoder().decode(secret.substring("whsec_".length()));
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key,"HmacSHA256"));
            mac.update((id+"."+timestamp+".").getBytes(StandardCharsets.UTF_8));
            String expected=Base64.getEncoder().encodeToString(mac.doFinal(body));
            for (String candidate:signatures.split("\\s+")) {
                if (candidate.startsWith("v1,") && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),candidate.substring(3).getBytes(StandardCharsets.US_ASCII))) return true;
            }
        } catch (Exception ignored) { return false; }
        return false;
    }
}
