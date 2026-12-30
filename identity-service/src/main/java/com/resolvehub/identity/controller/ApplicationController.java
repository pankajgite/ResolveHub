package com.resolvehub.identity.controller;

import com.resolvehub.identity.dto.Applications.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.service.ApplicationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/organizations/me/applications")
@RequiredArgsConstructor
public class ApplicationController {
    private final ApplicationService service;

    private StaffContext actor(Authentication auth) { return (StaffContext) auth.getDetails(); }

    @GetMapping
    public Listing list(Authentication auth,
            @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="") String search,
            @RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="name") String sort) {
        return service.list(actor(auth), page, size, search, status, sort);
    }

    @PostMapping
    public ResponseEntity<Created> create(Authentication auth,
            @Valid @RequestBody Create input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(
                service.create(actor(auth), input));
    }

    @GetMapping("/{id}")
    public App get(Authentication auth,
            @PathVariable UUID id) {
        return service.get(actor(auth), id);
    }

    @PatchMapping("/{id}")
    public App edit(Authentication auth,
            @PathVariable UUID id,
            @Valid @RequestBody Edit input) {
        return service.edit(actor(auth), id, input);
    }

    @PatchMapping("/{id}/status")
    public App status(Authentication auth,
            @PathVariable UUID id,
            @Valid @RequestBody Status input) {
        return service.status(actor(auth), id, input);
    }

    @GetMapping("/{id}/keys")
    public List<Key> keys(Authentication auth,
            @PathVariable UUID id) {
        return service.keys(actor(auth), id);
    }

    @PostMapping("/{id}/keys")
    public ResponseEntity<Issued> issue(Authentication auth,
            @PathVariable UUID id,
            @Valid @RequestBody Issue input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(
                service.issue(actor(auth), id, input));
    }

    @PostMapping("/{id}/keys/{keyId}/rotate")
    public ResponseEntity<Issued> rotate(Authentication auth,
            @PathVariable UUID id,
            @PathVariable UUID keyId,
            @Valid @RequestBody(required=false) Rotation input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(
                service.rotate(actor(auth), id, keyId, input));
    }

    @PostMapping("/{id}/keys/{keyId}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(Authentication auth,
            @PathVariable UUID id,
            @PathVariable UUID keyId) {
        service.revoke(actor(auth), id, keyId);
    }

    @GetMapping("/{id}/origins")
    public List<Origin> origins(Authentication auth,
            @PathVariable UUID id) {
        return service.origins(actor(auth), id);
    }

    @PostMapping("/{id}/origins")
    @ResponseStatus(HttpStatus.CREATED)
    public Origin add(Authentication auth,
            @PathVariable UUID id,
            @Valid @RequestBody OriginInput input) {
        return service.add(actor(auth), id, input);
    }

    @DeleteMapping("/{id}/origins/{originId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth,
            @PathVariable UUID id,
            @PathVariable UUID originId) {
        service.remove(actor(auth), id, originId);
    }

    @GetMapping("/{id}/widget-config")
    public Widget widget(Authentication auth,
            @PathVariable UUID id) {
        return service.widget(actor(auth), id);
    }

    @PutMapping("/{id}/widget-config")
    public Widget configure(Authentication auth,
            @PathVariable UUID id,
            @Valid @RequestBody Widget input) {
        return service.configure(actor(auth), id, input);
    }
}
