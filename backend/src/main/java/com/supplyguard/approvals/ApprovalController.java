package com.supplyguard.approvals;

import static com.supplyguard.approvals.ApprovalAccess.denied;
import static com.supplyguard.approvals.ApprovalModels.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/approvals")
class ApprovalController {
    private final ApprovalAccess access;
    private final ApprovalPolicyService policies;
    private final ApprovalWorkflow workflow;
    private final EligibilityService eligibility;
    private final RiskService risk;

    ApprovalController(ApprovalAccess access,ApprovalPolicyService policies,ApprovalWorkflow workflow,
                       EligibilityService eligibility,RiskService risk) {
        this.access=access;
        this.policies=policies;
        this.workflow=workflow;
        this.eligibility=eligibility;
        this.risk=risk;
    }

    @GetMapping("/workspaces")
    List<Workspace> workspaces(@AuthenticationPrincipal Jwt jwt) { return access.workspaces(jwt); }

    @GetMapping("/{org}/suppliers")
    List<Supplier> suppliers(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org) {
        return access.suppliers(org,access.member(jwt,org));
    }

    @GetMapping("/{org}/reviewers")
    List<Reviewer> reviewers(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org) {
        if (!access.member(jwt,org).admin()) throw denied();
        return access.reviewers(org);
    }

    @GetMapping("/{org}/policies")
    List<Policy> policies(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org) { return policies.history(jwt,org); }

    @PostMapping("/{org}/policies")
    @ResponseStatus(HttpStatus.CREATED)
    Policy publish(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@Valid @RequestBody PolicyInput input) {
        return policies.publish(jwt,org,input);
    }

    @GetMapping("/{org}/queue")
    List<Request> queue(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
                        @RequestParam(defaultValue="0") @Min(0) int page,
                        @RequestParam(defaultValue="20") @Min(1) @Max(100) int size) {
        return workflow.queue(jwt,org,page,size);
    }

    @PostMapping("/{org}/suppliers/{supplier}/requests")
    @ResponseStatus(HttpStatus.CREATED)
    Request start(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier,
                  @Valid @RequestBody StartInput input) {
        return workflow.start(jwt,org,supplier,input.idempotencyKey());
    }

    @GetMapping("/{org}/suppliers/{supplier}/history")
    Journey journey(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier) {
        return workflow.journey(jwt,org,supplier);
    }

    @PutMapping("/{org}/requests/{request}/steps/{step}/assignment")
    Request assign(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID request,
                   @PathVariable @Min(1) @Max(2) int step,@Valid @RequestBody Assign input) {
        return workflow.assign(jwt,org,request,step,input);
    }

    @PostMapping("/{org}/requests/{request}/steps/{step}/decision")
    Request decide(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID request,
                   @PathVariable @Min(1) @Max(2) int step,@Valid @RequestBody DecisionInput input) {
        return workflow.decide(jwt,org,request,step,input);
    }

    @PostMapping("/{org}/suppliers/{supplier}/suspend")
    Suspension suspend(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier,
                       @Valid @RequestBody SuspendInput input) {
        return workflow.suspension(jwt,org,supplier,input.idempotencyKey(),input.reason(),false);
    }

    @PostMapping("/{org}/suppliers/{supplier}/reinstate")
    Suspension reinstate(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier,
                         @Valid @RequestBody ReinstateInput input) {
        return workflow.suspension(jwt,org,supplier,input.suspensionId(),input.reason(),true);
    }

    @GetMapping("/{org}/suppliers/{supplier}/eligibility")
    Eligibility evaluate(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier) {
        return eligibility.evaluate(jwt,org,supplier);
    }

    @GetMapping("/{org}/suppliers/{supplier}/risk")
    Risk risk(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier) {
        return risk.read(jwt,org,supplier);
    }

    @PostMapping("/{org}/suppliers/{supplier}/risk/assessments")
    Assessment recordRisk(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID supplier,
                          @Valid @RequestBody RecordRisk input) {
        return risk.record(jwt,org,supplier,input.idempotencyKey());
    }
}
