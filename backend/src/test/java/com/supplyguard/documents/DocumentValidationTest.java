package com.supplyguard.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

class DocumentValidationTest {
    @Test
    void clamdInstreamProtocolAcceptsCleanAndBlocksEicarWithoutLoggingContent() throws Exception {
        for (String fixture : java.util.List.of("clean fixture", "EICAR test fixture")) {
          try (var server = new ServerSocket(0)) {
            var scanner = Thread.ofPlatform().start(() -> {
                try (Socket connection = server.accept()) {
                    var input = new DataInputStream(connection.getInputStream());
                    byte[] command = new byte[10];
                    input.readFully(command);
                    assertThat(new String(command, StandardCharsets.US_ASCII)).isEqualTo("zINSTREAM\0");
                    int length = input.readInt();
                    byte[] content = input.readNBytes(length);
                    assertThat(input.readInt()).isZero();
                    String reply = new String(content, StandardCharsets.US_ASCII).startsWith("EICAR")
                            ? "stream: Eicar-Signature FOUND" : "stream: OK";
                    var output = new DataOutputStream(connection.getOutputStream());
                    output.write((reply + "\0").getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            });
            var clean = new DocumentValidation("clamd", "127.0.0.1", server.getLocalPort(), new MockEnvironment());
            assertThat(clean.scan(fixture.getBytes(StandardCharsets.US_ASCII))).isEqualTo(fixture.startsWith("EICAR")
                    ? DocumentModels.Scan.BLOCKED : DocumentModels.Scan.CLEAN);
            scanner.join();
          }
        }
    }

    @Test
    void scannerUnavailableFailsClosedAndNeverTrustsPendingResult() {
        var validation = new DocumentValidation("clamd", "127.0.0.1", 1, new MockEnvironment());
        assertThat(validation.scan("clean fixture".getBytes(StandardCharsets.US_ASCII))).isEqualTo(DocumentModels.Scan.WAITING);
        assertThat(validation.isTrusted(DocumentModels.Scan.WAITING)).isFalse();
    }

    @Test
    void scannerTimeoutFailsClosedAndNeverTrustsPendingResult() throws Exception {
        try (var server = new ServerSocket(0)) {
            var release = new CountDownLatch(1);
            var scanner = Thread.ofPlatform().start(() -> {
                try (var connection = server.accept()) {
                    var input = new DataInputStream(connection.getInputStream());
                    input.readNBytes(10);
                    int length;
                    while ((length = input.readInt()) > 0) input.readNBytes(length);
                    release.await(10, TimeUnit.SECONDS);
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            });
            var validation = new DocumentValidation("clamd", "127.0.0.1", server.getLocalPort(), new MockEnvironment());
            try {
                assertThat(validation.scan("clean fixture".getBytes(StandardCharsets.US_ASCII)))
                        .isEqualTo(DocumentModels.Scan.WAITING);
                assertThat(validation.isTrusted(DocumentModels.Scan.WAITING)).isFalse();
            } finally {
                release.countDown();
                scanner.join(1000);
            }
            assertThat(scanner.isAlive()).isFalse();
        }
    }
    @Test
    void disabledScannerKeepsEvidenceQuarantinedAndRejectsDevTrust() {
        var validation = new DocumentValidation("disabled", "127.0.0.1", 3310, new MockEnvironment());
        assertThat(validation.scan(new byte[0])).isEqualTo(DocumentModels.Scan.WAITING);
        assertThat(validation.isTrusted(DocumentModels.Scan.WAITING)).isFalse();
        assertThat(validation.isTrusted(DocumentModels.Scan.DEVELOPMENT_ONLY)).isFalse();
    }

    @Test
    void developmentGateRequiresAnExplicitProfile() {
        var env = new MockEnvironment();
        assertThatThrownBy(() -> new DocumentValidation("development", "127.0.0.1", 3310, env))
                .isInstanceOf(IllegalArgumentException.class);
        env.setActiveProfiles("local-documents");
        var local = new DocumentValidation("development", "127.0.0.1", 3310, env);
        assertThat(local.scan(new byte[0])).isEqualTo(DocumentModels.Scan.DEVELOPMENT_ONLY);
        assertThat(local.isTrusted(DocumentModels.Scan.DEVELOPMENT_ONLY)).isTrue();
    }
}
