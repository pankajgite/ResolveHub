package com.resolvehub.identity.controller;

import com.resolvehub.identity.dto.Teams.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.service.TeamService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import java.util.*;

@RestController
@RequestMapping("/api/v1/organizations/me")
@RequiredArgsConstructor
public class TeamController {
    private final TeamService service;
    private StaffContext actor(Authentication auth) { return (StaffContext) auth.getDetails(); }

    private boolean available(JsonNode input) {
        var value = input.path("available");
        if (input.size()!=1 || !value.isBoolean()) throw new ManagementError(400,"INVALID_REQUEST");
        return value.asBoolean();
    }

    private Integer capacityValue(JsonNode input) {
        var value = input.path("maxActiveTickets");
        if (input.size()!=1 || !value.isNull() && (!value.isIntegralNumber() || !value.canConvertToInt()))
            throw new ManagementError(400,"INVALID_REQUEST");
        return value.isNull() ? null : value.asInt();
    }

    @GetMapping("/teams")
    public Page<Summary> list(Authentication auth,
            @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="") String search,
            @RequestParam(defaultValue="") String status) {
        return service.list(actor(auth), page, size, search, status);
    }

    @PostMapping("/teams")
    @ResponseStatus(HttpStatus.CREATED)
    public Summary create(Authentication auth,
            @Valid @RequestBody Create input) {
        return service.create(actor(auth), input);
    }

    @GetMapping("/teams/{team}")
    public Summary get(Authentication auth,
            @PathVariable UUID team) {
        return service.get(actor(auth), team);
    }

    @PatchMapping("/teams/{team}")
    public Summary rename(Authentication auth,
            @PathVariable UUID team,
            @Valid @RequestBody Rename input) {
        return service.edit(actor(auth), team, input.name(), null);
    }

    @PatchMapping("/teams/{team}/status")
    public Summary status(Authentication auth,
            @PathVariable UUID team,
            @Valid @RequestBody Status input) {
        return service.edit(actor(auth), team, null, input.status());
    }

    @GetMapping("/teams/{team}/members")
    public Page<Member> roster(Authentication auth,
            @PathVariable UUID team,
            @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) {
        return service.roster(actor(auth), team, page, size);
    }

    @PutMapping("/teams/{team}/members/{member}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assign(Authentication auth,
            @PathVariable UUID team,
            @PathVariable UUID member,
            @Valid @RequestBody Assignment input) {
        service.member(actor(auth), team, member, input);
    }

    @DeleteMapping("/teams/{team}/members/{member}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth,
            @PathVariable UUID team,
            @PathVariable UUID member) {
        service.member(actor(auth), team, member, null);
    }

    @GetMapping("/teams/{team}/applications")
    public List<Resource> applications(Authentication auth,
            @PathVariable UUID team) {
        return service.applications(actor(auth), team);
    }

    @PutMapping("/teams/{team}/applications/{app}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void map(Authentication auth,
            @PathVariable UUID team,
            @PathVariable UUID app) {
        service.map(actor(auth), team, app, true);
    }

    @DeleteMapping("/teams/{team}/applications/{app}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unmap(Authentication auth,
            @PathVariable UUID team,
            @PathVariable UUID app) {
        service.map(actor(auth), team, app, false);
    }

    @GetMapping("/applications/{app}/teams")
    public List<Resource> mappedTeams(Authentication auth,
            @PathVariable UUID app) {
        return service.mappedTeams(actor(auth), app);
    }

    @GetMapping("/my-teams")
    public List<Mine> mine(Authentication auth) {
        return service.mine(actor(auth));
    }

    @GetMapping("/my-availability")
    public Availability self(Authentication auth) {
        return service.self(actor(auth), null);
    }

    @PatchMapping("/my-availability")
    public Availability setSelf(Authentication auth,
            @RequestBody JsonNode input) {
        return service.self(actor(auth), available(input));
    }

    @PatchMapping("/staff/{member}/availability")
    public Availability availability(Authentication auth,
            @PathVariable UUID member,
            @RequestBody JsonNode input) {
        return service.update(actor(auth), member, available(input), null);
    }

    @PatchMapping("/staff/{member}/capacity")
    public Availability capacity(Authentication auth,
            @PathVariable UUID member,
            @RequestBody JsonNode input) {
        return service.update(actor(auth), member, null, capacityValue(input));
    }
}
