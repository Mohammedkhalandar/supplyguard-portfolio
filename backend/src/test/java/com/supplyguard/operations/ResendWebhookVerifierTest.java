package com.supplyguard.operations;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class ResendWebhookVerifierTest {
    private static final String KEY="test-webhook-signing-key";
    private static final String SECRET="whsec_"+Base64.getEncoder().encodeToString(KEY.getBytes(StandardCharsets.UTF_8));

    @Test void verifiesRawBodyAndRejectsTamperingAndStaleTimestamps() throws Exception {
        var verifier=new ResendWebhookVerifier(SECRET);
        String id="evt-one",timestamp=Long.toString(Instant.now().getEpochSecond());
        byte[] body="{\"type\":\"email.complained\"}".getBytes(StandardCharsets.UTF_8);
        String signature=signature(id,timestamp,body);
        assertThat(verifier.verify(id,timestamp,"v1,"+signature,body,Instant.now())).isTrue();
        assertThat(verifier.verify(id,timestamp,"v1,"+signature,java.util.Arrays.copyOf(body,body.length+1),Instant.now())).isFalse();
        assertThat(verifier.verify(id,"1","v1,"+signature,body,Instant.now())).isFalse();
        assertThat(new ResendWebhookVerifier("").verify(id,timestamp,"v1,"+signature,body,Instant.now())).isFalse();
    }

    private static String signature(String id,String timestamp,byte[] body) throws Exception {
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        mac.update((id+"."+timestamp+".").getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(mac.doFinal(body));
    }
}
