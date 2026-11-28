package com.supplyguard.operations;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class EmailAddressHasher {
    private final String key;
    EmailAddressHasher(@Value("${supplyguard.email.suppression-key:}") String key) { this.key=key; }

    String hash(String address) {
        if (key==null || key.length()<32) throw new IllegalStateException("Email suppression key is not configured.");
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(address.trim().toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) { throw new IllegalStateException("Email suppression hash is unavailable.",error); }
    }
}
