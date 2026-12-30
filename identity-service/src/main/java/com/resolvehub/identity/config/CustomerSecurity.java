package com.resolvehub.identity.config;

import com.resolvehub.identity.security.CustomerTokens;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.*;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.AuthenticationEntryPoint;

@Configuration
class CustomerSecurity {
    @Bean
    @Order(1)
    SecurityFilterChain customers(HttpSecurity http, CustomerTokens tokens) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults().basePath("/api/v1/auth");
        var guest = paths.matcher(HttpMethod.POST,"/guest");
        var exchange = paths.matcher(HttpMethod.POST,"/exchange");
        var routes = new OrRequestMatcher(guest,exchange,paths.matcher(HttpMethod.POST,"/otp/request"),
                paths.matcher(HttpMethod.POST,"/otp/verify"), paths.matcher(HttpMethod.POST,"/customer/convert"),
                paths.matcher(HttpMethod.POST,"/customer/context"),paths.matcher(HttpMethod.POST,"/customer/logout"));
        AuthenticationEntryPoint unauthorized = (req,res,error) -> {
            res.setStatus(401);
            res.setContentType("application/json");
            res.getWriter().write("{\"code\":\"UNAUTHORIZED\"}");
        };
        return http.securityMatcher(routes).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c->c.ignoringRequestMatchers(routes)).requestCache(c->c.disable())
                .authorizeHttpRequests(a->a.requestMatchers(guest,exchange).permitAll().anyRequest().authenticated())
                .exceptionHandling(e->e.authenticationEntryPoint(unauthorized))
                .oauth2ResourceServer(o->o.authenticationEntryPoint(unauthorized).jwt(j->j.decoder(tokens.decoder())))
                .build();
    }
}
