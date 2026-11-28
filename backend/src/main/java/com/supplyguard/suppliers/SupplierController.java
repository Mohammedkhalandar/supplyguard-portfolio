package com.supplyguard.suppliers;

import static com.supplyguard.suppliers.SupplierDtos.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class SupplierController {
    private static final String SUPPLIERS = "/organizations/{org}/suppliers";
    private final SupplierService service;

    SupplierController(SupplierService service) { this.service = service; }

    @GetMapping("/workspaces")
    List<Workspace> workspaces(@AuthenticationPrincipal Jwt jwt) { return service.workspaces(jwt); }

    @GetMapping(SUPPLIERS)
    Page list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
              @RequestParam(defaultValue = "0") @Min(0) int page,
              @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
              @RequestParam(defaultValue = "") @Size(max = 160) String search,
              @RequestParam(required = false) Status status,
              @RequestParam(defaultValue = "NAME") Sort sort) {
        return service.list(jwt, org, page, size, search, status, sort);
    }

    @PostMapping(SUPPLIERS)
    ResponseEntity<Supplier> create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org,
                                    @Valid @RequestBody Create input) {
        var created = service.create(jwt, org, input);
        return ResponseEntity.created(URI.create("/api/organizations/" + org + "/suppliers/" + created.id())).body(created);
    }

    @GetMapping(SUPPLIERS + "/{supplier}")
    Supplier details(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID supplier) {
        return service.details(jwt, org, supplier);
    }

    @PutMapping(SUPPLIERS + "/{supplier}")
    Supplier update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID supplier,
                    @Valid @RequestBody Update input) {
        return service.update(jwt, org, supplier, input);
    }

    @GetMapping(SUPPLIERS + "/{supplier}/invitations")
    List<Invitation> invitations(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID supplier) {
        return service.invitations(jwt, org, supplier);
    }

    @PostMapping(SUPPLIERS + "/{supplier}/invitations")
    ResponseEntity<CreatedInvitation> invite(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID org, @PathVariable UUID supplier) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(service.invite(jwt, org, supplier));
    }

    @PostMapping("/invitations/accept")
    ResponseEntity<Void> accept(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Accept input) {
        service.accept(jwt, input.token());
        return ResponseEntity.noContent().build();
    }
}
