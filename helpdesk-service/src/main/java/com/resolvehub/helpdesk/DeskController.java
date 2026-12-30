package com.resolvehub.helpdesk;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@RequestMapping("/api/v1/helpdesk")
@lombok.RequiredArgsConstructor
class DeskController {
    static final String C="/applications/{app}/categories", T="/applications/{app}/tickets";
    private final Access access;
    private final DeskService service;
    private final HttpServletRequest request;

    enum State { ACTIVE, INACTIVE }
    enum Priority { LOW, MEDIUM, HIGH, CRITICAL }
    enum Status { OPEN, ASSIGNED, IN_PROGRESS, WAITING_FOR_CUSTOMER, RESOLVED, REOPENED, CLOSED }
    enum Source { AI_HANDOFF, WIDGET_MANUAL, PORTAL_MANUAL, AGENT_MANUAL }

    record NewCategory(@NotBlank @Size(max=120) String name,
            @NotBlank @Size(max=80) @Pattern(regexp="[a-z0-9]+(-[a-z0-9]+)*") String slug,
            @Size(max=1000) String description) {}
    record Edit(@NotBlank @Size(max=120) String name,@Size(max=1000) String description) {}
    record Change(@NotNull State status) {}
    record TicketInput(@NotBlank @Size(max=200) String title,@NotBlank @Size(max=8000) String description,
                       @NotNull UUID categoryId,Priority priority) {}
    record Filter(@Min(0) @Max(1000000) Integer page,@Min(1) @Max(100) Integer size,
                  @Size(max=200) String search, Status status,Priority priority) {}
    record CategoryFilter(@Min(0) @Max(1000000) Integer page,@Min(1) @Max(100) Integer size,
                         @Size(max=120) String search,State status) {}

    @GetMapping(C)
    Object categories(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@Valid @ModelAttribute CategoryFilter filter) {
        return service.categories(access.check(jwt,request,app,"TICKET_CATEGORY_READ"),filter);
    }
    @PostMapping("/customer/categories")
    Object active(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody CategoryFilter filter) {
        return service.categories(access.check(jwt,request,null,"CUSTOMER_CATEGORIES"),filter);
    }
    @GetMapping(C+"/{id}")
    Object category(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@PathVariable UUID id) {
        return service.category(access.check(jwt,request,app,"TICKET_CATEGORY_READ"),id);
    }
    @PostMapping(C) @ResponseStatus(HttpStatus.CREATED)
    Object create(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@Valid @RequestBody NewCategory input) {
        return service.create(access.check(jwt,request,app,"TICKET_CATEGORY_MANAGE"),input);
    }
    @PatchMapping(C+"/{id}")
    Object edit(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@PathVariable UUID id,@Valid @RequestBody Edit edit) {
        return service.change(access.check(jwt,request,app,"TICKET_CATEGORY_MANAGE"),id,edit,null);
    }
    @PatchMapping(C+"/{id}/status")
    Object change(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@PathVariable UUID id,@Valid @RequestBody Change change) {
        return service.change(access.check(jwt,request,app,"TICKET_CATEGORY_MANAGE"),id,null,change.status());
    }
    @PostMapping("/customer/tickets") @ResponseStatus(HttpStatus.CREATED)
    Object submit(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody TicketInput input,
                  @RequestHeader("Idempotency-Key") String key) {
        if (!key.matches("[a-zA-Z0-9_.:-]{1,128}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return service.submit(access.check(jwt,request,null,"TICKET_CREATE_OWN"),key,input);
    }
    @GetMapping(T)
    Object list(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@Valid @ModelAttribute Filter filter) {
        return service.tickets(access.check(jwt,request,app,"TICKET_READ"),filter);
    }
    @GetMapping(T+"/{id}")
    Object ticket(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID app,@PathVariable UUID id) {
        return service.detail(access.check(jwt,request,app,"TICKET_READ"),id);
    }
    @PostMapping("/customer/tickets/search")
    Object search(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Filter filter) {
        return service.tickets(access.check(jwt,request,null,"TICKET_READ_OWN"),filter);
    }
    @PostMapping("/customer/tickets/{id}/view")
    Object own(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return service.detail(access.check(jwt,request,null,"TICKET_READ_OWN"),id);
    }

    @ExceptionHandler({org.springframework.web.bind.MethodArgumentNotValidException.class,
        org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.bind.MissingRequestHeaderException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Object invalid() { return Map.of("code","INVALID_REQUEST"); }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> failure(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("code",HttpStatus.valueOf(ex.getStatusCode().value()).name()));
    }
    @ExceptionHandler(DuplicateKeyException.class) @ResponseStatus(HttpStatus.CONFLICT)
    Object conflict() { return Map.of("code","CONFLICT"); }
}
