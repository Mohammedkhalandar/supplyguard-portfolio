package com.supplyguard.documents;

import static com.supplyguard.documents.DocumentModels.MAX_BYTES;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

import java.io.IOException;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

interface DocumentStorage {
    void write(UUID key, byte[] bytes);
    byte[] read(UUID key);
    void delete(UUID key);

    static DocumentFailure unavailable() {
        return new DocumentFailure(SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Document storage is temporarily unavailable.");
    }

    @Configuration(proxyBeanMethods = false)
    class Settings {
        @Bean
        DocumentStorage documentStorage(
                @Value("${supplyguard.documents.storage:local}") String mode,
                @Value("${supplyguard.documents.directory:.cache/document-objects}") String directory,
                @Value("${supplyguard.documents.s3-endpoint:}") String endpoint,
                @Value("${supplyguard.documents.s3-bucket:}") String bucket,
                @Value("${supplyguard.documents.s3-region:us-east-1}") String region) {
            return switch (mode) {
                case "local" -> new Local(Path.of(directory).toAbsolutePath().normalize());
                case "s3" -> {
                    if (bucket.isBlank()) throw new IllegalArgumentException("Configure a private document bucket.");
                    var builder = S3Client.builder().region(Region.of(region)).forcePathStyle(!endpoint.isBlank())
                            .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(20))
                                    .apiCallAttemptTimeout(Duration.ofSeconds(8)));
                    if (!endpoint.isBlank()) {
                        builder.endpointOverride(URI.create(endpoint))
                                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                                .serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build());
                    }
                    yield new S3(builder.build(), bucket);
                }
                default -> throw new IllegalArgumentException("Unsupported document storage mode.");
            };
        }
    }

    record Local(Path root) implements DocumentStorage {
        private Path object(UUID key) { return root.resolve(key + ".object"); }
        private Path staging(UUID key) { return root.resolve(key + ".part"); }

        @Override public void write(UUID key, byte[] bytes) {
            try {
                Files.createDirectories(root);
                Files.write(staging(key), bytes);
                try {
                    Files.move(staging(key), object(key), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException exception) {
                    Files.move(staging(key), object(key), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException exception) { throw unavailable(); }
        }

        @Override public byte[] read(UUID key) {
            try (var input = Files.newInputStream(object(key))) {
                return input.readNBytes(MAX_BYTES + 1);
            } catch (IOException exception) { throw unavailable(); }
        }

        @Override public void delete(UUID key) {
            try {
                Files.deleteIfExists(object(key));
                Files.deleteIfExists(staging(key));
            } catch (IOException exception) { throw unavailable(); }
        }
    }

    record S3(S3Client client, String bucket) implements DocumentStorage, AutoCloseable {
        @Override public void write(UUID key, byte[] bytes) {
            try {
                client.putObject(r -> r.bucket(bucket).key(key.toString()).contentType("application/octet-stream"),
                        RequestBody.fromBytes(bytes));
            } catch (software.amazon.awssdk.core.exception.SdkException exception) { throw unavailable(); }
        }

        @Override public byte[] read(UUID key) {
            try (var input = client.getObject(r -> r.bucket(bucket).key(key.toString()))) {
                return input.readNBytes(MAX_BYTES + 1);
            } catch (IOException | software.amazon.awssdk.core.exception.SdkException exception) { throw unavailable(); }
        }

        @Override public void delete(UUID key) {
            try {
                client.deleteObject(r -> r.bucket(bucket).key(key.toString()));
            } catch (software.amazon.awssdk.core.exception.SdkException exception) { throw unavailable(); }
        }

        @Override public void close() { client.close(); }
    }
}
