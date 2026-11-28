package com.supplyguard.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

@EnabledIfEnvironmentVariable(named = "SUPPLYGUARD_TEST_S3_ENDPOINT", matches = ".+")
class DocumentS3Test {
    @Test
    void writesReadsAndDeletesPrivateBytesThroughS3Protocol() {
        var storage = (DocumentStorage.S3) new DocumentStorage.Settings().documentStorage("s3", "",
                System.getenv("SUPPLYGUARD_TEST_S3_ENDPOINT"), bucket(), "us-east-1");
        try (storage) {
            var key = UUID.randomUUID();
            var bytes = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
            try {
                storage.write(key, bytes);
                assertThat(storage.read(key)).isEqualTo(bytes);
            } finally {
                storage.delete(key);
            }
            storage.delete(key);
            assertThatThrownBy(() -> storage.read(key)).isInstanceOf(DocumentFailure.class);
        }
    }

    @Test
    void s3TimeoutFailsClosedAndStorageRecoversAtConfiguredEndpoint() throws Exception {
        var accepted = new AtomicBoolean();
        try (var blackhole = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread.ofPlatform().daemon().start(() -> {
                try (var socket = blackhole.accept()) {
                    accepted.set(true);
                    Thread.sleep(25_000);
                } catch (Exception ignored) { }
            });
            var unavailable = (DocumentStorage.S3) new DocumentStorage.Settings().documentStorage("s3", "",
                    "http://127.0.0.1:" + blackhole.getLocalPort(), bucket(), "us-east-1");
            long started = System.nanoTime();
            try (unavailable) {
                assertThatThrownBy(() -> unavailable.write(UUID.randomUUID(), "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII)))
                        .isInstanceOfSatisfying(DocumentFailure.class, failure -> {
                            assertThat(failure.status).isEqualTo(SERVICE_UNAVAILABLE);
                            assertThat(failure.code).isEqualTo("STORAGE_UNAVAILABLE");
                        });
            }
            assertThat(accepted).isTrue();
            assertThat((System.nanoTime() - started) / 1_000_000).isGreaterThanOrEqualTo(7_000);
        }

        var storage = (DocumentStorage.S3) new DocumentStorage.Settings().documentStorage("s3", "",
                System.getenv("SUPPLYGUARD_TEST_S3_ENDPOINT"), bucket(), "us-east-1");
        var key = UUID.randomUUID();
        var bytes = "recovered S3 storage probe".getBytes(StandardCharsets.US_ASCII);
        try {
            storage.write(key, bytes);
            assertThat(storage.read(key)).isEqualTo(bytes);
        } finally {
            storage.delete(key);
            storage.close();
        }
    }

    private static String bucket() {
        return System.getenv().getOrDefault("SUPPLYGUARD_TEST_S3_BUCKET", "supplyguard-verification");
    }
}
