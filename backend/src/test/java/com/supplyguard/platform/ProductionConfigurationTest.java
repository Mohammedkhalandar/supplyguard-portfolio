package com.supplyguard.platform;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;

class ProductionConfigurationTest {
    @Test void acceptsPrivateStorageAndTlsConfiguration() {
        assertThatCode(()->ProductionConfiguration.validate(
            "jdbc:postgresql://db.example.test/supplyguard?sslmode=verify-full", "https://id.example.test/realms/supplyguard",
            "https://app.example.test", "s3", "private-documents", "clamd", "clamav.internal", "",
            false, "https://app.example.test", "", "", "", ""))
            .doesNotThrowAnyException();
    }

    @Test void rejectsDatabaseTlsDowngradeAndPublicStorageMode() {
        assertThatThrownBy(()->ProductionConfiguration.validate(
            "jdbc:postgresql://db.example.test/supplyguard?sslmode=require", "https://id.example.test/realm",
            "https://app.example.test", "s3", "private-documents", "clamd", "clamav.internal", "",
            false, "https://app.example.test", "", "", "", ""))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("verify-full");
        assertThatThrownBy(()->ProductionConfiguration.validate(
            "jdbc:postgresql://db.example.test/supplyguard?sslmode=verify-full", "https://id.example.test/realm",
            "https://app.example.test", "local", "", "clamd", "clamav.internal", "",
            false, "https://app.example.test", "", "", "", ""))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("S3");
    }

    @Test void enabledExternalEmailRequiresSignedFeedbackAndSuppressionKey() {
        assertThatThrownBy(()->ProductionConfiguration.validate(
            "jdbc:postgresql://db.example.test/supplyguard?sslmode=verify-full", "https://id.example.test/realm",
            "https://app.example.test", "s3", "private-documents", "clamd", "clamav.internal", "",
            true, "https://app.example.test", "api-key", "sender@example.test", "", ""))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("signed feedback");
    }
}
