package com.supplyguard.operations;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations")
class OperationsController {
    private static final String AUDIENCE="""
        AND ((j.kind='REVIEWER_ASSIGNED' AND :role='REVIEWER')
          OR (j.kind NOT IN ('REVIEWER_ASSIGNED','DOCUMENT_CORRECTIONS') AND :role IN ('ADMIN','PROCUREMENT'))
          OR (j.kind NOT IN ('REVIEWER_ASSIGNED','INVITATION_CREATED') AND :role='SUPPLIER' AND EXISTS(
              SELECT 1 FROM supplier_contacts c WHERE c.organization_id=i.organization_id
                AND c.supplier_id=j.supplier_id AND c.user_id=i.recipient_id)))
        """;
    private final OperationsAccess access;
    private final OperationsAnalytics analytics;
    private final JdbcClient db;
    private final EmailPreferenceService emailPreferences;
    OperationsController(OperationsAccess access,OperationsAnalytics analytics,JdbcClient db,EmailPreferenceService emailPreferences) {
        this.access=access;this.analytics=analytics;this.db=db;this.emailPreferences=emailPreferences;
    }

    @GetMapping("/workspaces")
    List<OperationsAccess.Workspace> workspaces(@AuthenticationPrincipal Jwt jwt) { return access.workspaces(jwt); }

    @GetMapping("/{org}/dashboard")
    OperationsAnalytics.Dashboard dashboard(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
        @RequestParam(defaultValue="30") @Min(1) @Max(90) int days) { return analytics.dashboard(jwt,org,days); }

    @GetMapping("/{org}/records")
    List<OperationsAnalytics.Drill> records(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
        @RequestParam OperationsAnalytics.Filter filter,@RequestParam(defaultValue="30") @Min(1) @Max(90) int days,
        @RequestParam(defaultValue="0") @Min(0) @Max(1000) int page,@RequestParam(defaultValue="20") @Min(1) @Max(50) int size) {
        return analytics.records(jwt,org,filter,days,page,size);
    }

    @GetMapping("/{org}/activity")
    List<OperationsAnalytics.Event> activity(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
        @RequestParam(defaultValue="0") @Min(0) @Max(1000) int page,@RequestParam(defaultValue="20") @Min(1) @Max(50) int size) {
        return analytics.activity(jwt,org,page,size);
    }

    @GetMapping("/{org}/notifications")
    Inbox notifications(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
        @RequestParam(defaultValue="0") @Min(0) @Max(1000) int page,@RequestParam(defaultValue="20") @Min(1) @Max(50) int size) {
        var actor=access.member(jwt,org);
        String visible="""
            FROM notification_inbox i JOIN notification_jobs j ON j.organization_id=i.organization_id AND j.id=i.job_id
            WHERE i.organization_id=:org AND i.recipient_id=:actor
            """+AUDIENCE;
        var entries=db.sql("SELECT j.id,j.supplier_id,j.kind,i.delivered_at,i.read_at "+visible
            +" ORDER BY i.delivered_at DESC,j.id LIMIT :size OFFSET :offset")
            .param("org",org).param("actor",actor.id()).param("role",actor.role()).param("size",size).param("offset",(long)page*size)
            .query((r,n)->new Notice(r.getObject("id",UUID.class),r.getObject("supplier_id",UUID.class),r.getString("kind"),
                OperationsAnalytics.at(r,"delivered_at"),OperationsAnalytics.at(r,"read_at"))).list();
        long unread=db.sql("SELECT count(*) "+visible+" AND i.read_at IS NULL").param("org",org).param("actor",actor.id())
            .param("role",actor.role()).query(Long.class).single();
        return new Inbox(entries,unread);
    }

    @PutMapping("/{org}/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID id) {
        var actor=access.member(jwt,org);
        int count=db.sql("""
            UPDATE notification_inbox i SET read_at=COALESCE(i.read_at,statement_timestamp()) FROM notification_jobs j
            WHERE j.id=i.job_id AND i.organization_id=:org AND i.recipient_id=:actor AND i.job_id=:id
            """+AUDIENCE).param("org",org).param("actor",actor.id()).param("id",id).param("role",actor.role()).update();
        if (count==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Notification not found.");
    }

    @PutMapping("/{org}/notifications/email-preference")
    EmailPreferenceService.Preference emailPreference(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
        @Valid @RequestBody EmailPreferenceRequest request) {
        return emailPreferences.update(jwt,org,request.enabled());
    }
    @GetMapping("/{org}/notifications/email-preference")
    EmailPreferenceService.Preference emailPreference(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org) {
        return emailPreferences.read(jwt,org);
    }
    @GetMapping("/{org}/notification-jobs")
    List<Delivery> jobs(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,
        @RequestParam(defaultValue="0") @Min(0) @Max(1000) int page,@RequestParam(defaultValue="20") @Min(1) @Max(50) int size) {
        requireAdmin(jwt,org);
        return db.sql("""
            SELECT id,kind,status,attempts,available_at FROM notification_jobs
            WHERE organization_id=:org ORDER BY created_at DESC,id LIMIT :size OFFSET :offset
            """).param("org",org).param("size",size).param("offset",(long)page*size).query((r,n)->new Delivery(
                r.getObject("id",UUID.class),r.getString("kind"),r.getString("status"),r.getInt("attempts"),
                OperationsAnalytics.at(r,"available_at"))).list();
    }

    @GetMapping("/{org}/notification-jobs/{id}/attempts")
    List<Attempt> attempts(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID org,@PathVariable UUID id) {
        requireAdmin(jwt,org);
        boolean exists=db.sql("SELECT EXISTS(SELECT 1 FROM notification_jobs WHERE organization_id=:org AND id=:id)")
            .param("org",org).param("id",id).query(Boolean.class).single();
        if (!exists) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Notification job not found.");
        return db.sql("SELECT attempt,outcome,attempted_at FROM notification_attempts WHERE job_id=:id ORDER BY attempt")
            .param("id",id).query((r,n)->new Attempt(r.getInt("attempt"),r.getString("outcome"),
                OperationsAnalytics.at(r,"attempted_at"))).list();
    }

    private void requireAdmin(Jwt jwt,UUID org) {
        if (!"ADMIN".equals(access.member(jwt,org).role()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Delivery details require an administrator.");
    }

    record EmailPreferenceRequest(@NotNull Boolean enabled) {}
    record Inbox(List<Notice> items,long unread) {}
    record Notice(UUID id,UUID supplierId,String kind,Instant deliveredAt,Instant readAt) {}
    record Delivery(UUID id,String kind,String status,int attempts,Instant availableAt) {}
    record Attempt(int attempt,String outcome,Instant attemptedAt) {}
}
