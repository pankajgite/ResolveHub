package com.resolvehub.identity.controller;

import com.resolvehub.identity.dto.Management.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.enums.TenantMembershipStatus;
import com.resolvehub.identity.service.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequiredArgsConstructor
public class OrganizationController {
    private static final String ORG = "/api/v1/organizations/me";
    private static final String STAFF = ORG + "/staff";
    private final OrganizationService organizations;
    private final InvitationService invitations;

    private StaffContext actor(Authentication auth) { return (StaffContext) auth.getDetails(); }

    @GetMapping(ORG)
    public Organization get(Authentication auth) { return organizations.get(actor(auth)); }

    @PatchMapping(ORG)
    public Organization update(Authentication auth, @Valid @RequestBody Update update) {
        return organizations.update(actor(auth),update);
    }

    @GetMapping(STAFF)
    public Page list(Authentication auth, @RequestParam(defaultValue="0") int page,
                     @RequestParam(defaultValue="20") int size, @RequestParam(defaultValue="") String search,
                     @RequestParam(required=false) TenantMembershipStatus status,
                     @RequestParam(defaultValue="name") String sort) {
        return organizations.list(actor(auth),page,size,search,status,sort);
    }

    @GetMapping(STAFF + "/{id}")
    public Staff staff(Authentication auth, @PathVariable UUID id) { return organizations.staff(actor(auth),id); }

    @PostMapping(STAFF + "/invitations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,?> invite(Authentication auth, @Valid @RequestBody Invite invite) {
        return Map.of("membershipId",invitations.invite(actor(auth),invite),"code","INVITATION_PENDING");
    }

    @PostMapping(STAFF + "/{id}/resend-invitation")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,String> resend(Authentication auth, @PathVariable UUID id) {
        invitations.change(actor(auth),id,true);
        return Map.of("code","INVITATION_PENDING");
    }

    @PostMapping(STAFF + "/{id}/cancel-invitation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(Authentication auth, @PathVariable UUID id) { invitations.change(actor(auth),id,false); }

    @PatchMapping(STAFF + "/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void status(Authentication auth, @PathVariable UUID id, @Valid @RequestBody Status status) {
        organizations.status(actor(auth),id,status.status());
    }

    @PutMapping(STAFF + "/{id}/admin-role")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void admin(Authentication auth, @PathVariable UUID id, @Valid @RequestBody Admin admin) {
        organizations.admin(actor(auth),id,admin.enabled());
    }

    @PostMapping("/api/v1/auth/staff/accept-invitation")
    public ResponseEntity<?> accept(@RequestBody Accept accept, HttpServletRequest request) {
        return invitations.accept(accept,request.getRemoteAddr())
                ? ResponseEntity.ok(Map.of("code","INVITATION_ACCEPTED"))
                : ResponseEntity.badRequest().body(Map.of("code","INVALID_INVITATION"));
    }
}
