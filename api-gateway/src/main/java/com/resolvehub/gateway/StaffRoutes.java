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
    static final String AUTH = "/api/v1/auth/";
    static final String EXCHANGE = AUTH+"exchange";
    static final String GUEST = AUTH+"guest";
    static final String REQUEST = AUTH+"otp/request";
    static final String VERIFY = AUTH+"otp/verify";
    static final String CONVERT = AUTH+"customer/convert";
    static final java.util.Set<String> CUSTOMERS = java.util.Set.of(GUEST,EXCHANGE,REQUEST,VERIFY,CONVERT,
            AUTH+"customer/context",AUTH+"customer/logout");
    static final String HEALTH = "/actuator/health";
    static final String ORG = "/api/v1/organizations/me";
    private static final String STAFF = ORG + "/staff";
    private static final java.util.regex.Pattern MEMBER = java.util.regex.Pattern.compile(
            STAFF + "/[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}(/[^/]+)?");

    private static final String APPS = ORG + "/applications";
    private static final String ID = "/[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}";
    private static final Map<HttpMethod,java.util.regex.Pattern> APPLICATIONS = Map.of(
            HttpMethod.GET, java.util.regex.Pattern.compile(APPS + "(?:" + ID + "(?:/keys|/origins|/widget-config|/teams)?)?"),
            HttpMethod.POST, java.util.regex.Pattern.compile(APPS + "(?:" + ID + "(?:/origins|/keys(?:" + ID + "/(?:rotate|revoke))?))?"),
            HttpMethod.PATCH, java.util.regex.Pattern.compile(APPS + ID + "(?:/status)?"),
            HttpMethod.PUT, java.util.regex.Pattern.compile(APPS + ID + "/widget-config"),
            HttpMethod.DELETE, java.util.regex.Pattern.compile(APPS + ID + "/origins" + ID));

    private static final String TEAMS = ORG + "/teams";
    private static final java.util.regex.Pattern TEAM = java.util.regex.Pattern.compile(TEAMS + ID);
    private static final java.util.regex.Pattern TEAM_LIST = java.util.regex.Pattern.compile(TEAMS + ID + "/(members|applications)");
    private static final java.util.regex.Pattern TEAM_LINK = java.util.regex.Pattern.compile(TEAMS + ID + "/(members|applications)" + ID);
    private static final java.util.regex.Pattern TEAM_STATUS = java.util.regex.Pattern.compile(TEAMS + ID + "/status");

    private static boolean management(String path, HttpMethod method) {
        if ((ORG + "/my-teams").equals(path)) return HttpMethod.GET.equals(method);
        if ((ORG + "/my-availability").equals(path) || TEAM.matcher(path).matches())
            return HttpMethod.GET.equals(method) || HttpMethod.PATCH.equals(method);
        if (TEAMS.equals(path)) return HttpMethod.POST.equals(method) || HttpMethod.GET.equals(method);
        if (TEAM_STATUS.matcher(path).matches()) return HttpMethod.PATCH.equals(method);
        if (TEAM_LIST.matcher(path).matches()) return HttpMethod.GET.equals(method);
        if (TEAM_LINK.matcher(path).matches()) return HttpMethod.PUT.equals(method) || HttpMethod.DELETE.equals(method);
        if (path.startsWith(APPS)) {
            var pattern = APPLICATIONS.get(method);
            return pattern != null && pattern.matcher(path).matches();
        }
        if (ORG.equals(path)) return HttpMethod.GET.equals(method) || HttpMethod.PATCH.equals(method);
        if (STAFF.equals(path)) return HttpMethod.GET.equals(method);
        if ((STAFF + "/invitations").equals(path)) return HttpMethod.POST.equals(method);
        var match = MEMBER.matcher(path);
        if (!match.matches()) return false;
        String suffix = match.group(1);
        if (suffix == null) return HttpMethod.GET.equals(method);
        return switch (suffix) {
            case "/resend-invitation", "/cancel-invitation" -> HttpMethod.POST.equals(method);
            case "/status", "/capacity", "/availability" -> HttpMethod.PATCH.equals(method);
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

    static final String DESK="/api/v1/helpdesk/";
    static final String OWN=DESK+"customer/";
    private static final String UUID_PATH="[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}";
    static boolean customerDesk(String path) {
        return path.equals(OWN+"categories") || path.equals(OWN+"tickets") || path.equals(OWN+"tickets/search")
            || path.matches(OWN+"tickets/"+UUID_PATH+"/view");
    }
    static boolean desk(ServerWebExchange exchange) {
        var request=exchange.getRequest();
        String path=request.getURI().getRawPath();
        if (!path.startsWith(DESK)) return false;
        String base=DESK+"applications/"+UUID_PATH+"/";
        return switch(request.getMethod().name()) {
            case "GET" -> path.matches(base+"(categories|tickets|work)(/"+UUID_PATH+")?")
                    || path.matches(base+"(routing|tickets/"+UUID_PATH+"/(assignments|candidates))");
            case "PUT" -> path.matches(base+"(routing|categories/"+UUID_PATH+"/route)");
            case "PATCH" -> path.matches(base+"categories/"+UUID_PATH+"(/status)?");
            case "POST" -> customerDesk(path) || path.matches(base+"(categories|tickets/"+UUID_PATH+"/assignments)");
            default -> false;
        };
    }

    static boolean matches(ServerWebExchange exchange) {
        var request = exchange.getRequest();
        String path = request.getURI().getRawPath();
        return desk(exchange) || (request.getMethod()==HttpMethod.POST && CUSTOMERS.contains(path))
                || request.getMethod().equals(ROUTES.get(path)) || management(path,request.getMethod());
    }

    @Bean
    RouteLocator identityRoutes(RouteLocatorBuilder builder, @Value("${identity.uri}") String upstream,
            @Value("${helpdesk.uri}") String helpdesk) {
        return builder.routes().route("helpdesk",r->r.predicate(StaffRoutes::desk).uri(helpdesk))
            .route("identity-staff", r -> r.predicate(x->!desk(x) && matches(x)).uri(upstream)).build();
    }

    @Bean
    HttpClientCustomizer noTransportRetry() {
        return client -> client.disableRetry(true);
    }
}
