package com.supplyguard.operations;

import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Value;

@Service
class EmailPreferenceService {
    private final JdbcClient db;
    private final OperationsAccess access;
    private final Validator validator;
    private final EmailAddressHasher hasher;
    private final boolean deliveryEnabled;
    EmailPreferenceService(JdbcClient db,OperationsAccess access,Validator validator,EmailAddressHasher hasher,
                           @Value("${supplyguard.email.enabled:false}") boolean deliveryEnabled) {
        this.db=db;this.access=access;this.validator=validator;this.hasher=hasher;
        this.deliveryEnabled=deliveryEnabled;
    }

    Preference read(Jwt jwt,UUID organizationId) {
        var member=access.member(jwt,organizationId);
        boolean enabled=db.sql("SELECT email_enabled FROM notification_email_preferences WHERE organization_id=:org AND user_id=:user")
            .param("org",organizationId).param("user",member.id()).query(Boolean.class).optional().orElse(false);
        String email=jwt.getClaimAsString("email");
        boolean verified=Boolean.TRUE.equals(jwt.getClaim("email_verified")) &&
            validator.validate(new VerifiedAddress(email==null?"":email.trim())).isEmpty();
        return new Preference(enabled,verified,deliveryEnabled);
    }

    @Transactional
    Preference update(Jwt jwt,UUID organizationId,boolean enabled) {
        var member=access.member(jwt,organizationId);
        if(!enabled) {
            db.sql("""
                INSERT INTO notification_email_preferences(organization_id,user_id,email_enabled)
                VALUES(:org,:user,false)
                ON CONFLICT(organization_id,user_id) DO UPDATE SET email_address=NULL,verified_at=NULL,email_enabled=false,email_hash=NULL,updated_at=statement_timestamp()
                """).param("org",organizationId).param("user",member.id()).update();
            db.sql("""
                UPDATE notification_email_outbox SET status='CANCELLED',claimed_at=NULL
                WHERE organization_id=:org AND recipient_id=:user AND status IN ('PENDING','PROCESSING')
                """).param("org",organizationId).param("user",member.id()).update();
            return new Preference(false,canEnable(jwt),deliveryEnabled);
        }
        if(!Boolean.TRUE.equals(jwt.getClaim("email_verified")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A verified identity email is required to enable email notifications.");
        String address=jwt.getClaimAsString("email");
        var errors=validator.validate(new VerifiedAddress(address==null?"":address.trim()));
        if(!errors.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The verified identity email is invalid.");
        String normalized=address.trim();
        String hash=hasher.hash(normalized);
        db.sql("INSERT INTO notification_email_address_controls(email_hash) VALUES(:hash) ON CONFLICT DO NOTHING")
            .param("hash",hash).update();
        boolean suppressed=db.sql("SELECT suppressed FROM notification_email_address_controls WHERE email_hash=:hash FOR UPDATE")
            .param("hash",hash).query(Boolean.class).single();
        if(suppressed) throw new ResponseStatusException(HttpStatus.CONFLICT,"This email address cannot be enabled for notifications.");
        String locale=locale(jwt.getClaimAsString("locale"));
        db.sql("""
            INSERT INTO notification_email_preferences(organization_id,user_id,email_address,verified_at,email_enabled,email_hash,locale)
            VALUES(:org,:user,:email,statement_timestamp(),true,:hash,:locale)
            ON CONFLICT(organization_id,user_id) DO UPDATE SET email_address=EXCLUDED.email_address,
                verified_at=EXCLUDED.verified_at,email_enabled=true,email_hash=EXCLUDED.email_hash,locale=EXCLUDED.locale,updated_at=statement_timestamp()
            """).param("org",organizationId).param("user",member.id()).param("email",normalized).param("hash",hash).param("locale",locale).update();
        return new Preference(true,true,deliveryEnabled);
    }

    private boolean canEnable(Jwt jwt) {
        String email=jwt.getClaimAsString("email");
        return Boolean.TRUE.equals(jwt.getClaim("email_verified")) &&
            validator.validate(new VerifiedAddress(email==null?"":email.trim())).isEmpty();
    }
    record Preference(boolean enabled,boolean canEnable,boolean deliveryEnabled) {}
    private static String locale(String value) {
        if(value==null || value.isBlank()) return "en";
        String language=value.split("[-_]")[0].toLowerCase(java.util.Locale.ROOT);
        return language.equals("es")?"es":"en";
    }
    private record VerifiedAddress(@NotBlank @Email @Size(max=254) String value) {}
}
