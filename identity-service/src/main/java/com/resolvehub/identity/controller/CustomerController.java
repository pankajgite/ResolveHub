package com.resolvehub.identity.controller;

import com.resolvehub.identity.dto.Customers.*;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.service.CustomerSessions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import java.util.*;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class CustomerController {
    private final CustomerSessions sessions;

    private String single(HttpServletRequest req,String name) {
        var values = Collections.list(req.getHeaders(name));
        if (values.size()!=1 || values.getFirst().contains(",")) throw new ManagementError(401,"UNAUTHORIZED");
        return values.getFirst();
    }

    private ResponseEntity<Issued> issued(Issued result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping("/guest")
    public ResponseEntity<Issued> guest(@Valid @RequestBody Guest body,HttpServletRequest request) {
        return issued(sessions.guest(body.publicKey(),single(request,"Origin")));
    }

    @PostMapping("/exchange")
    public ResponseEntity<Issued> exchange(@Valid @RequestBody Exchange body,HttpServletRequest request) {
        if (request.getHeader("Origin")!=null) throw new ManagementError(403,"BACKEND_ONLY");
        return issued(sessions.exchange(single(request,"X-ResolveHub-Secret-Key"),body));
    }

    @PostMapping("/otp/request")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Challenge request(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Email body,HttpServletRequest request) {
        String source = request.getRemoteAddr();
        if (request.getHeader("X-ResolveHub-Source")!=null && ("127.0.0.1".equals(source)
                || "0:0:0:0:0:0:0:1".equals(source)))
            source = single(request,"X-ResolveHub-Source");
        return sessions.request(jwt,single(request,"Origin"),body.email(),source);
    }

    @PostMapping("/otp/verify")
    public ResponseEntity<?> verify(@AuthenticationPrincipal Jwt jwt,@RequestBody JsonNode data,HttpServletRequest request) {
        UUID id;
        try { id=UUID.fromString(data.path("challengeId").asString("")); }
        catch (IllegalArgumentException invalid) { throw new ManagementError(400,"INVALID_CODE"); }
        var code = data.path("code");
        var result = sessions.verify(jwt,single(request,"Origin"),id,code.isString() ? code.asString() : "");
        return result==null ? ResponseEntity.badRequest().body(Map.of("code","INVALID_CODE")) : issued(result);
    }

    @PostMapping("/customer/context")
    public Context context(@AuthenticationPrincipal Jwt jwt,HttpServletRequest request) {
        return sessions.context(jwt,single(request,"Origin"));
    }

    @PostMapping("/customer/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal Jwt jwt,HttpServletRequest request) {
        sessions.logout(jwt,single(request,"Origin"));
    }

    @PostMapping("/customer/convert")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void convert(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Proof proof,HttpServletRequest request) {
        sessions.convert(jwt,single(request,"Origin"),proof.guestToken());
    }
}
