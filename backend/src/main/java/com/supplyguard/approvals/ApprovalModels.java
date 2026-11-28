package com.supplyguard.approvals;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class ApprovalModels {
    enum Decision { APPROVED, REJECTED, CHANGES_REQUESTED }
    enum Status { ELIGIBLE, INELIGIBLE, PENDING_REVIEW, SUSPENDED }
    enum RiskFactor { MISSING_EVIDENCE, RECENT_EXPIRY, REPEATED_REJECTION, INACTIVE_ONBOARDING, OPEN_ISSUES }

    record PolicyInput(@NotBlank @Size(max = 120) String name, @NotNull @Min(1) @Max(2) Integer steps,
                       @NotNull Boolean separationOfDuties,
                       @NotNull @Size(min = 5, max = 5) Map<RiskFactor, @NotNull @Min(0) @Max(100) Integer> weights,
                       @NotNull @PositiveOrZero Integer expectedVersion) {}
    record Policy(int version, String name, int steps, boolean separationOfDuties, Instant publishedAt, Map<RiskFactor,Integer> weights) {}
    record Assign(@NotNull UUID reviewerId, @NotNull @PositiveOrZero Integer revision) {}
    record DecisionInput(@NotNull Decision decision, @NotBlank @Size(max = 2000) String reason,
                         @NotNull @PositiveOrZero Integer revision) {}
    record StartInput(@NotNull UUID idempotencyKey) {}
    record SuspendInput(@NotNull UUID idempotencyKey, @NotBlank @Size(max = 2000) String reason) {}
    record ReinstateInput(@NotNull UUID suspensionId, @NotBlank @Size(max = 2000) String reason) {}
    record RecordRisk(@NotNull UUID idempotencyKey) {}
    record Workspace(UUID id, String name, String role) {}
    record Supplier(UUID id, String name, String onboardingStatus) {}
    record Reviewer(UUID id, String subject) {}
    record Step(int number, UUID reviewerId, String decision, String reason, UUID decidedBy, Instant decidedAt) {}
    record Request(UUID id, UUID supplierId, String supplierName, int policyVersion, int revision, String status,
                   UUID submittedBy, Instant submittedAt, Instant resolvedAt, List<Step> steps, boolean canDecide) {}
    record Suspension(UUID id, Instant suspendedAt, String reason, Instant reinstatedAt, String reinstatementReason) {}
    record Audit(UUID id, UUID requestId, UUID actorId, String action, String detail, Instant timestamp) {}
    record Journey(Integer currentPolicyVersion, List<Request> requests, List<Suspension> suspensions, List<Audit> audit) {}
    record Reason(String code, UUID requirementId, String requirementName, String explanation, String remediation) {}
    record Evidence(UUID requirementId, String name, UUID documentId, String state, Instant expiresAt) {}
    record Eligibility(UUID organizationId, UUID supplierId, Instant evaluatedAt, Integer policyVersion,
                       Status status, boolean eligible, List<Reason> reasons, List<Evidence> evidence) {}
    record Factor(RiskFactor code, int count, int weight, long points, String explanation) {}
    record Assessment(UUID id, int policyVersion, Instant assessedAt, int score, List<Factor> factors) {}
    record Risk(Assessment current, List<Assessment> history) {}
}
