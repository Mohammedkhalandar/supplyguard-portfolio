package com.supplyguard.documents;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class DocumentModels {
    static final int MAX_BYTES = 10 * 1024 * 1024;
    enum State { DRAFT, UPLOADED, VALIDATING, PENDING_REVIEW, APPROVED, REJECTED, CHANGES_REQUESTED, REVOKED, UPLOAD_EXPIRED }
    enum Decision { APPROVED, REJECTED, CHANGES_REQUESTED, REVOKED }
    enum Scan { WAITING, CLEAN, DEVELOPMENT_ONLY, FAILED, BLOCKED }
    enum Coverage { MISSING, PENDING, VALID, EXPIRED, REJECTED, CHANGES_REQUESTED, REVOKED }
    record RequirementInput(@NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{1,39}") String code,
                            @NotBlank @Size(max = 120) String name,
                            @NotNull @Size(max = 1000) String description,
                            @Pattern(regexp = "[A-Z]{2}") String country,
                            @NotNull Boolean mandatory, @NotNull Boolean enabled,
                            @Min(1) @Max(3650) Integer validityDays,
                            @NotNull UUID reviewerId, @PositiveOrZero Integer version) {}
    record Requirement(UUID id, String code, String name, String description, String country, boolean mandatory,
                       boolean enabled, Integer validityDays, UUID reviewerId, int version) {}
    record Reviewer(UUID id, String identity) {}
    record UploadInput(@NotBlank @Size(max = 180) String filename,
                       @NotNull @Min(1) @Max(MAX_BYTES) Integer sizeBytes,
                       @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String sha256) {}
    record Upload(UUID sessionId, UUID documentId, UUID versionId, int number, Instant expiresAt) {}
    record Version(UUID id, int number, State state, Scan scanStatus, String filename, String contentType,
                   int sizeBytes, Instant createdAt, Instant expiresAt, boolean canPreview, boolean canReview) {}
    record Evidence(UUID id, UUID supplierId, String supplierName, UUID requirementId, String requirementName,
                    Version current, Coverage coverage) {}
    record RequirementCoverage(UUID requirementId, String requirementName, boolean mandatory, UUID documentId,
                               Coverage coverage) {}
    record History(UUID versionId, int versionNumber, UUID actorId, String action, State previousState,
                   State newState, String reason, Instant timestamp) {}
    record Detail(Evidence document, List<Version> versions, List<History> history, Upload resumeUpload) {}
    record DecisionInput(@NotNull Decision decision, @NotBlank @Size(max = 2000) String reason, LocalDate validUntil) {}
    record Workspace(UUID id, String name, String role) {}
    record Supplier(UUID id, String name) {}
    record Page(List<Evidence> items, int page, int size, long total) {}
    record Content(String filename, String type, byte[] bytes) {}
}
