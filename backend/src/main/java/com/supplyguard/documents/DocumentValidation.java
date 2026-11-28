package com.supplyguard.documents;

import static com.supplyguard.documents.DocumentModels.Scan;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class DocumentValidation {
    private final String mode;
    private final String host;
    private final int port;

    DocumentValidation(@Value("${supplyguard.documents.scanner:disabled}") String mode,
                       @Value("${supplyguard.documents.clamd-host:127.0.0.1}") String host,
                       @Value("${supplyguard.documents.clamd-port:3310}") int port,
                       Environment environment) {
        if ("development".equals(mode) && !environment.matchesProfiles("local-documents")) {
            throw new IllegalArgumentException("The development document gate requires the local-documents profile.");
        }
        if (!java.util.Set.of("disabled", "development", "clamd").contains(mode)) {
            throw new IllegalArgumentException("Unsupported document scanner mode.");
        }
        this.mode = mode;
        this.host = host;
        this.port = port;
    }

    boolean isTrusted(Scan result) {
        return result == Scan.CLEAN || (result == Scan.DEVELOPMENT_ONLY && "development".equals(mode));
    }

    public boolean trustsDevelopmentEvidence() {
        return isTrusted(Scan.DEVELOPMENT_ONLY);
    }

    Scan scan(byte[] bytes) {
        return switch (mode) {
            case "development" -> Scan.DEVELOPMENT_ONLY;
            case "clamd" -> clamScan(bytes);
            default -> Scan.WAITING;
        };
    }

    private Scan clamScan(byte[] bytes) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 2000);
            socket.setSoTimeout(8000);
            var output = new DataOutputStream(socket.getOutputStream());
            output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int offset = 0; offset < bytes.length; ) {
                int length = Math.min(8192, bytes.length - offset);
                output.writeInt(length);
                output.write(bytes, offset, length);
                offset += length;
            }
            output.writeInt(0);
            output.flush();
            var input = socket.getInputStream();
            var reply = new StringBuilder();
            for (int i = 0; i < 512; i++) {
                int character = input.read();
                if (character == 0) {
                    if ("stream: OK".contentEquals(reply)) return Scan.CLEAN;
                    if (reply.toString().endsWith(" FOUND")) return Scan.BLOCKED;
                    return Scan.WAITING;
                }
                if (character == -1) break;
                reply.append((char) character);
            }
        } catch (IOException exception) {
            return Scan.WAITING;
        }
        return Scan.WAITING;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    static String contentType(byte[] bytes) {
        if (has(bytes, 0, 0x25, 0x50, 0x44, 0x46, 0x2d)) {
            var tail = new String(bytes, Math.max(0, bytes.length - 1024), Math.min(bytes.length, 1024), StandardCharsets.US_ASCII);
            if (tail.stripTrailing().endsWith("%%EOF")) return "application/pdf";
        }
        if (has(bytes, 0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
                && has(bytes, 12, 0x49, 0x48, 0x44, 0x52)
                && has(bytes, bytes.length - 12, 0, 0, 0, 0, 0x49, 0x45, 0x4e, 0x44)) return "image/png";
        if (has(bytes, 0, 0xff, 0xd8, 0xff) && has(bytes, bytes.length - 2, 0xff, 0xd9)) return "image/jpeg";
        throw new DocumentFailure(UNPROCESSABLE_CONTENT, "UNSUPPORTED_FILE", "The file bytes do not match an allowed PDF, PNG, or JPEG format.");
    }

    private static boolean has(byte[] bytes, int offset, int... expected) {
        if (offset < 0 || bytes.length - offset < expected.length) return false;
        for (int i = 0; i < expected.length; i++) if (Byte.toUnsignedInt(bytes[offset + i]) != expected[i]) return false;
        return true;
    }
}
