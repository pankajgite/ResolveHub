package com.resolvehub.gateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.web.server.ServerWebExchange;

import java.util.Map;

@Configuration
class StaffRoutes {
    static final String BASE = "/api/v1/auth/staff/";
    static final String ME = BASE + "me";
    static final String HEALTH = "/actuator/health";
    static final String ORG = "/api/v1/organizations/me";
    private static final String STAFF = ORG + "/staff";
    private static final java.util.regex.Pattern MEMBER = java.util.regex.Pattern.compile(
            STAFF + "/[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}(/[^/]+)?");

    private static boolean management(String path, HttpMethod method) {
        if (ORG.equals(path)) return HttpMethod.GET.equals(method) || HttpMethod.PATCH.equals(method);
        if (STAFF.equals(path)) return HttpMethod.GET.equals(method);
        if ((STAFF + "/invitations").equals(path)) return HttpMethod.POST.equals(method);
        var match = MEMBER.matcher(path);
        if (!match.matches()) return false;
        String suffix = match.group(1);
        if (suffix == null) return HttpMethod.GET.equals(method);
        return switch (suffix) {
            case "/resend-invitation", "/cancel-invitation" -> HttpMethod.POST.equals(method);
            case "/status" -> HttpMethod.PATCH.equals(method);
            case "/admin-role" -> HttpMethod.PUT.equals(method);
            default -> false;
        };
    }

    private static final Map<String, HttpMethod> ROUTES = Map.of(
            BASE + "register", HttpMethod.POST,
            BASE + "verify-email", HttpMethod.POST,
            BASE + "resend-verification", HttpMethod.POST,
            BASE + "login", HttpMethod.POST,
            BASE + "accept-invitation", HttpMethod.POST,
            BASE + "logout", HttpMethod.POST,
            BASE + "refresh", HttpMethod.POST,
            BASE + "csrf", HttpMethod.GET,
            BASE + "jwks", HttpMethod.GET,
            ME, HttpMethod.GET);

    static boolean matches(ServerWebExchange exchange) {
        var request = exchange.getRequest();
        String path = request.getURI().getRawPath();
        return request.getMethod().equals(ROUTES.get(path)) || management(path,request.getMethod());
    }

    @Bean
    RouteLocator identityRoutes(RouteLocatorBuilder builder, @Value("${identity.uri}") String upstream) {
        return builder.routes().route("identity-staff", r -> r.predicate(StaffRoutes::matches).uri(upstream)).build();
    }

    @Bean
    HttpClientCustomizer noTransportRetry() {
        return client -> client.disableRetry(true);
    }
}
