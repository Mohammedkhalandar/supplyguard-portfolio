package com.supplyguard.suppliers;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class SupplierDtos {
    enum Status { ACTIVE, INACTIVE }
    enum Sort {
        NAME("lower(name) ASC, id ASC"),
        UPDATED("updated_at DESC, id ASC");

        final String sql;
        Sort(String sql) { this.sql = sql; }
    }

    record Create(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Email @Size(max = 254) String contactEmail,
            @NotBlank @Pattern(regexp = "[A-Z]{2}") String country) {}
    record Update(
            @NotBlank @Size(max = 160) String name,
            @NotBlank @Email @Size(max = 254) String contactEmail,
            @NotBlank @Pattern(regexp = "[A-Z]{2}") String country,
            @NotNull Status status,
            @NotNull @PositiveOrZero Long version) {}
    record Supplier(UUID id, String name, String contactEmail, String country, Status status,
                    long version, Instant createdAt, Instant updatedAt) {}
    record Page(List<Supplier> items, int page, int size, long total) {}
    record Workspace(UUID id, String name, String role, boolean canManageSuppliers) {}
    record Invitation(UUID id, String email, Instant expiresAt, Instant acceptedAt) {}
    record EmailPreview(String to, String subject, String body, String acceptanceUrl) {}
    record CreatedInvitation(Invitation invitation, EmailPreview localEmailPreview) {}
    record Accept(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token) {}
}
