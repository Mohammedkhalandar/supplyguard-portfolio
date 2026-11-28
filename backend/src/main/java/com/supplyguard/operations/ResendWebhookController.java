package com.supplyguard.operations;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ResendWebhookController {
    private static final int MAX_BODY=64*1024;
    private final HttpServletRequest request;
    private final ResendWebhookVerifier verifier;
    private final EmailAddressHasher hasher;
    private final JdbcClient db;
    private final JsonMapper json=JsonMapper.builder().build();
    private final String secret;

    ResendWebhookController(HttpServletRequest request,ResendWebhookVerifier verifier,EmailAddressHasher hasher,
                            JdbcClient db,@Value("${supplyguard.email.webhook-secret:}") String secret) {
        this.request=request;this.verifier=verifier;this.hasher=hasher;this.db=db;this.secret=secret;
    }

    @PostMapping("/api/v1/webhooks/resend")
    @Transactional
    org.springframework.http.ResponseEntity<Void> receive() {
        if (secret==null || secret.isBlank()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Email feedback is not configured.");
        String eventId=request.getHeader("svix-id"),timestamp=request.getHeader("svix-timestamp"),signature=request.getHeader("svix-signature");
        byte[] body=readLimited();
        if (!verifier.verify(eventId,timestamp,signature,body,Instant.now())) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid webhook signature.");
        JsonNode root;
        try { root=json.readTree(body); } catch (tools.jackson.core.JacksonException error) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid webhook payload."); }
        String type=root.path("type").asText("");
        JsonNode data=root.path("data");
        String providerId=data.path("email_id").asText("");
        if (providerId.isBlank() || providerId.length()>255 || type.length()>64)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid webhook payload.");
        int inserted=db.sql("INSERT INTO notification_email_webhook_events(message_id,event_type) VALUES(:id,:type) ON CONFLICT DO NOTHING")
            .param("id",eventId).param("type",type).update();
        if (inserted==0) return org.springframework.http.ResponseEntity.noContent().build();
        if (!type.equals("email.bounced") && !type.equals("email.complained") && !type.equals("email.suppressed"))
            return org.springframework.http.ResponseEntity.noContent().build();
        JsonNode recipients=data.path("to");
        if (!recipients.isArray() || recipients.size()!=1 || !recipients.get(0).isTextual())
            return org.springframework.http.ResponseEntity.noContent().build();
        String address=recipients.get(0).asText();
        if (address.isBlank() || address.length()>254) return org.springframework.http.ResponseEntity.noContent().build();
        boolean permanent=type.equals("email.complained") || type.equals("email.suppressed") ||
            (type.equals("email.bounced") && data.path("bounce").path("type").asText("").equalsIgnoreCase("Permanent"));
        if (!permanent) return org.springframework.http.ResponseEntity.noContent().build();
        String hash=hasher.hash(address);
        var sent=db.sql("""
            SELECT e.organization_id,e.recipient_id,e.recipient_email_hash FROM notification_email_outbox e
            WHERE e.provider_message_id=:provider AND e.status='SENT' AND e.recipient_email_hash=:hash
            ORDER BY e.sent_at DESC LIMIT 1
            """).param("provider",providerId).param("hash",hash).query((r,n)->new SentRecipient(r.getObject("organization_id",java.util.UUID.class),r.getObject("recipient_id",java.util.UUID.class),r.getString("recipient_email_hash"))).optional();
        if(sent.isEmpty()) {
            boolean recorded=db.sql("SELECT EXISTS(SELECT 1 FROM notification_email_outbox WHERE provider_message_id=:provider AND status='SENT')")
                .param("provider",providerId).query(Boolean.class).single();
            if(!recorded) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Provider message is not recorded yet.");
            return org.springframework.http.ResponseEntity.noContent().build();
        }
        if (sent.get().emailHash()==null || !MessageDigest.isEqual(hash.getBytes(java.nio.charset.StandardCharsets.US_ASCII),sent.get().emailHash().getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
            return org.springframework.http.ResponseEntity.noContent().build();
        db.sql("INSERT INTO notification_email_address_controls(email_hash) VALUES(:hash) ON CONFLICT DO NOTHING").param("hash",hash).update();
        db.sql("SELECT email_hash FROM notification_email_address_controls WHERE email_hash=:hash FOR UPDATE").param("hash",hash).query(String.class).single();
        String reason=type.equals("email.complained")?"COMPLAINT":type.equals("email.suppressed")?"PROVIDER_SUPPRESSED":"PERMANENT_BOUNCE";
        db.sql("""
            UPDATE notification_email_address_controls SET suppressed=true,suppression_reason=:reason,source_event_id=:event,suppressed_at=statement_timestamp()
            WHERE email_hash=:hash AND NOT suppressed
            """).param("reason",reason).param("event",eventId).param("hash",hash).update();
        db.sql("UPDATE notification_email_preferences SET email_enabled=false,email_address=NULL,verified_at=NULL,updated_at=statement_timestamp() WHERE email_hash=:hash")
            .param("hash",hash).update();
        db.sql("""
            UPDATE notification_email_outbox SET status='CANCELLED',claimed_at=NULL,failure_code='RECIPIENT_SUPPRESSED'
            WHERE status IN ('PENDING','PROCESSING') AND (organization_id,recipient_id) IN
              (SELECT organization_id,user_id FROM notification_email_preferences WHERE email_hash=:hash)
            """).param("hash",hash).update();
        return org.springframework.http.ResponseEntity.noContent().build();
    }

    private record SentRecipient(java.util.UUID organizationId,java.util.UUID userId,String emailHash) {}

    private byte[] readLimited() {
        try (var input=request.getInputStream();var output=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[4096]; int count,total=0;
            while ((count=input.read(buffer))!=-1) { total+=count; if (total>MAX_BODY) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Webhook payload is too large."); output.write(buffer,0,count); }
            return output.toByteArray();
        } catch (IOException error) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unable to read webhook payload."); }
    }
}
