package com.supplyguard.documents;

import static com.supplyguard.documents.DocumentModels.*;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/documents")
class DocumentController {
    private final DocumentAccess access;
    private final RequirementService requirements;
    private final DocumentQueries queries;
    private final DocumentWorkflow workflow;

    DocumentController(DocumentAccess access, RequirementService requirements, DocumentQueries queries, DocumentWorkflow workflow) {
        this.access = access;
        this.requirements = requirements;
        this.queries = queries;
        this.workflow = workflow;
    }

    @GetMapping("/workspaces")
    List<Workspace> workspaces(@AuthenticationPrincipal Jwt jwt) { return access.workspaces(jwt); }

    @GetMapping("/{org}/suppliers")
    List<Supplier> suppliers(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) { return queries.suppliers(jwt, org); }

    @GetMapping("/{org}/reviewers")
    List<Reviewer> reviewers(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) { return requirements.reviewers(jwt, org); }

    @GetMapping("/{org}/requirements")
    List<Requirement> requirements(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org) { return requirements.list(jwt, org); }

    @PostMapping("/{org}/requirements")
    @ResponseStatus(HttpStatus.CREATED)
    Requirement create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @Valid @RequestBody RequirementInput input) {
        return requirements.save(jwt, org, null, input);
    }

    @PutMapping("/{org}/requirements/{requirement}")
    Requirement update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID requirement,
                       @Valid @RequestBody RequirementInput input) {
        return requirements.save(jwt, org, requirement, input);
    }

    @GetMapping("/{org}/suppliers/{supplier}/coverage")
    List<RequirementCoverage> coverage(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID supplier) {
        return queries.coverage(jwt, org, supplier);
    }

    @PostMapping("/{org}/suppliers/{supplier}/requirements/{requirement}/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    Upload initiate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID supplier,
                    @PathVariable UUID requirement, @Valid @RequestBody UploadInput input) {
        return workflow.initiate(jwt, org, supplier, requirement, input);
    }

    @PutMapping(value = "/{org}/uploads/{session}", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void upload(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID session, HttpServletRequest request)
            throws IOException {
        workflow.upload(jwt, org, session, request.getInputStream());
    }

    @PostMapping("/{org}/uploads/{session}/finalize")
    ResponseEntity<Detail> finish(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID session) {
        Detail detail = workflow.finalizeUpload(jwt, org, session);
        return ResponseEntity.status(detail.document().current().state() == State.VALIDATING ? 202 : 200).body(detail);
    }

    @DeleteMapping("/{org}/uploads/{session}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID session) {
        workflow.cancel(jwt, org, session);
    }

    @GetMapping("/{org}/inventory")
    Page list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @RequestParam(required = false) UUID supplier,
              @RequestParam(required = false) State state, @RequestParam(required = false) @Min(1) @Max(365) Integer expiresIn,
              @RequestParam(defaultValue = "false") boolean expired, @RequestParam(defaultValue = "") @Size(max = 160) String search,
              @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if (expired && expiresIn != null) throw new DocumentFailure(HttpStatus.BAD_REQUEST, "INVALID_EXPIRATION_FILTER", "Choose one expiration filter.");
        return queries.list(jwt, org, supplier, state, expiresIn, expired, search, page, size);
    }

    @GetMapping("/{org}/inventory/{document}")
    Detail detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID document) {
        return queries.detail(jwt, org, document);
    }

    @GetMapping("/{org}/inventory/{document}/history")
    List<History> history(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID document) {
        return queries.history(jwt, org, document);
    }

    @GetMapping("/{org}/inventory/{document}/versions/{version}/content")
    ResponseEntity<byte[]> content(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
                                   @PathVariable UUID document, @PathVariable UUID version) {
        Content file = workflow.content(jwt, org, document, version);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentLength(file.bytes().length)
                .contentType(MediaType.parseMediaType(file.type())).header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox; default-src 'none'")
                .header("Content-Disposition", ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .body(file.bytes());
    }

    @PostMapping("/{org}/inventory/{document}/versions/{version}/decisions")
    Detail decide(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID document,
                  @PathVariable UUID version, @Valid @RequestBody DecisionInput input) {
        return workflow.decide(jwt, org, document, version, input);
    }
}
