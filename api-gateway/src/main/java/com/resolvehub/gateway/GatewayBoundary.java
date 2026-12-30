package com.resolvehub.gateway;

import org.slf4j.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class GatewayBoundary implements WebFilter {
    private static final Logger LOG = LoggerFactory.getLogger(GatewayBoundary.class);
    private static final String ID = "X-Correlation-ID";
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Set<String> ALLOWED = Set.of("accept", "accept-encoding", "accept-language",
            "authorization", "content-type", "content-length", "cookie", "x-xsrf-token", "origin",
            "user-agent", "host", "transfer-encoding");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        long start = System.nanoTime();
        var request = exchange.getRequest();
        var values = request.getHeaders().get(ID);
        String id = values != null && values.size() == 1 && SAFE.matcher(values.getFirst()).matches()
                ? values.getFirst() : UUID.randomUUID().toString();
        var response = exchange.getResponse();
        response.beforeCommit(() -> {
            response.getHeaders().set(ID, id);
            return Mono.empty();
        });
        String path = request.getURI().getRawPath();
        boolean routed = StaffRoutes.matches(exchange);
        boolean health = HttpMethod.GET.equals(request.getMethod()) && StaffRoutes.HEALTH.equals(path);
        Mono<Void> result;
        if (!routed && !health) {
            result = error(exchange, 404, "NOT_FOUND");
        } else {
            var clean = request.mutate().headers(headers -> {
                for (String name : new ArrayList<>(headers.headerSet().stream().map(Map.Entry::getKey).toList())) {
                    if (path.equals(StaffRoutes.EXCHANGE) && name.equalsIgnoreCase("X-ResolveHub-Secret-Key")) continue;
                    if (path.equals(StaffRoutes.OWN+"tickets") && name.equalsIgnoreCase("Idempotency-Key")) continue;
                    if (!ALLOWED.contains(name.toLowerCase(Locale.ROOT))) headers.remove(name);
                }
                if (StaffRoutes.CUSTOMERS.contains(path) || StaffRoutes.desk(exchange)) {
                    headers.remove("Cookie");
                    headers.remove("X-XSRF-TOKEN");
                    if (path.equals(StaffRoutes.REQUEST))
                        headers.set("X-ResolveHub-Source",request.getRemoteAddress()==null ? "unknown"
                                : request.getRemoteAddress().getAddress().getHostAddress());
                }
                headers.set(ID, id);
            }).build();
            result = chain.filter(exchange.mutate().request(clean).build())
                    .onErrorResume(ex -> {
                        if (response.isCommitted()) return Mono.error(ex);
                        if (ex instanceof ResponseStatusException status && status.getStatusCode().value() == 504
                                || ex instanceof java.util.concurrent.TimeoutException
                                || ex instanceof io.netty.handler.timeout.TimeoutException)
                            return error(exchange, 504, "UPSTREAM_TIMEOUT");
                        if (ex instanceof org.springframework.security.core.AuthenticationException)
                            return error(exchange, 401, "UNAUTHORIZED");
                        if (ex instanceof org.springframework.security.access.AccessDeniedException)
                            return error(exchange, 403, "FORBIDDEN");
                        return error(exchange, 502, "UPSTREAM_UNAVAILABLE");
                    });
        }
        return result.doFinally(signal -> LOG.info("correlationId={} method={} path={} status={} durationMs={}",
                id, request.getMethod(), routed || health ? path : "unmatched",
                response.getStatusCode() == null ? 200 : response.getStatusCode().value(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
    }

    static Mono<Void> error(ServerWebExchange exchange, int status, String code) {
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatusCode.valueOf(status));
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] bytes = ("{\"code\":\"" + code + "\"}").getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }
}
