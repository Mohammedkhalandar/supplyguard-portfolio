package com.supplyguard.platform;

import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods=false)
@Profile("production")
class ProductionConfiguration {
    @Bean FlywayMigrationStrategy productionReleaseGuard(
        @Value("${spring.datasource.url}") String databaseUrl,
        @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
        @Value("${supplyguard.frontend-origin}") String frontend,
        @Value("${supplyguard.documents.storage}") String storage,
        @Value("${supplyguard.documents.s3-bucket}") String bucket,
        @Value("${supplyguard.documents.scanner}") String scanner,
        @Value("${supplyguard.documents.clamd-host}") String clamd,
        @Value("${supplyguard.documents.s3-endpoint:}") String endpoint,
        @Value("${supplyguard.email.enabled:false}") boolean emailEnabled,
        @Value("${supplyguard.email.app-url}") String emailAppUrl,
        @Value("${supplyguard.email.api-key:}") String emailKey,
        @Value("${supplyguard.email.from:}") String emailFrom,
        @Value("${supplyguard.email.webhook-secret:}") String webhookSecret,
        @Value("${supplyguard.email.suppression-key:}") String suppressionKey) {
        return flyway -> {
            validate(databaseUrl,issuer,frontend,storage,bucket,scanner,clamd,endpoint,emailEnabled,emailAppUrl,emailKey,emailFrom,webhookSecret,suppressionKey);
            flyway.migrate();
        };
    }

    static void validate(String databaseUrl,String issuer,String frontend,String storage,String bucket,String scanner,String clamd,
        String endpoint,boolean emailEnabled,String emailAppUrl,String emailKey,String emailFrom,String webhookSecret,String suppressionKey) {
            if(!databaseUrl.startsWith("jdbc:postgresql:") || !databaseUrl.matches(".*[?&]sslmode=verify-full(?:&.*)?$"))
                throw new IllegalStateException("Production PostgreSQL URL must require sslmode=verify-full.");
            requireHttpsOrigin(issuer,"OIDC issuer"); requireHttpsOrigin(frontend,"frontend origin"); requireHttpsOrigin(emailAppUrl,"email application URL");
            if(!"s3".equals(storage) || bucket.isBlank()) throw new IllegalStateException("Production document storage must use a configured S3 bucket.");
            if(!"clamd".equals(scanner) || clamd.isBlank()) throw new IllegalStateException("Production document scanning must use ClamAV.");
            if(!endpoint.isBlank()) requireHttpsOrigin(endpoint,"S3 endpoint");
            if(emailEnabled && (emailKey.isBlank() || emailFrom.isBlank() || !webhookSecret.startsWith("whsec_") || suppressionKey.length()<32))
                throw new IllegalStateException("Enabled production email requires provider, sender, signed feedback, and suppression configuration.");
    }

    private static void requireHttpsOrigin(String value,String name) {
        try {
            URI uri=URI.create(value);
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null)
                throw new IllegalArgumentException();
        } catch(RuntimeException error) { throw new IllegalStateException("Production "+name+" must be an HTTPS origin."); }
    }
}
