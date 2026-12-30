package com.resolvehub.identity.service;

import com.resolvehub.identity.dto.Applications.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.repository.*;
import com.resolvehub.identity.security.IntegrationCredentials;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional
public class ApplicationService {
    private final OrganizationService organizations;
    private final CustomerRevocation customerSessions;
    private final ApplicationRepository apps;
    private final IntegrationKeyRepository keys;
    private final AllowedOriginRepository origins;
    private final WidgetConfigRepository widgets;
    private final IntegrationCredentials credentials;
    private final IdentityAuditLogRepository logs;
    private final ObjectMapper json;
    private final Clock clock;

    private static ManagementError invalid() { return new ManagementError(400,"INVALID_REQUEST"); }
    private static ManagementError missing() { return new ManagementError(404,"RESOURCE_NOT_FOUND"); }
    private static ManagementError conflict() { return new ManagementError(409,"APPLICATION_CONFLICT"); }
    private static void checkText(String s) {
        if (s != null && (s.indexOf(0)>=0 || s.contains("rh_sk_"))) throw invalid();
    }

    private UUID authorize(StaffContext user, boolean write, boolean key) {
        UUID tenant = organizations.authorize(user,"APPLICATION_MANAGE",write,true).getId();
        if (key) organizations.authorize(user,"API_KEY_ROTATE",false,true);
        return tenant;
    }

    private Application app(StaffContext user, UUID id, boolean write, boolean key) {
        UUID tenant = authorize(user,write,key);
        return (write ? apps.findLockedByTenantIdAndId(tenant,id) : apps.findByTenantIdAndId(tenant,id))
                .orElseThrow(ApplicationService::missing);
    }

    private void audit(StaffContext actor, UUID app, String action, String type, UUID id) {
        logs.save(new IdentityAuditLog(actor.organizationId(),actor.staffId(),action,type,id,clock.instant(),app));
    }

    public Created create(StaffContext actor, Create input) {
        UUID tenant = authorize(actor,true,true);
        checkText(input.name());
        checkText(input.description());
        if (apps.existsByTenantIdAndSlug(tenant,input.slug())) throw conflict();
        var a = new Application();
        a.setTenantId(tenant);
        a.setName(input.name().strip());
        a.setSlug(input.slug());
        a.setDescription(input.description());
        apps.saveAndFlush(a);
        var config = new WidgetConfig();
        config.setTenantId(tenant);
        config.setApplicationId(a.getId());
        widgets.save(config);
        audit(actor,a.getId(),"APPLICATION_CREATED","APPLICATION",a.getId());
        var pub = generate(actor,a,"PUBLIC_WIDGET",null,null,null);
        var backend = generate(actor,a,"SECRET_API",null,null,null);
        return new Created(new App(a),pub.key(),backend.key(),backend.secret());
    }

    @Transactional(readOnly=true)
    public Listing list(StaffContext actor,int page,int size,String search,String status,String sort) {
        UUID tenant = authorize(actor,false,false);
        checkText(search);
        if (page<0 || size<1 || size>100 || (long)page*size>Integer.MAX_VALUE || search.length()>150
                || !Set.of("","ACTIVE","INACTIVE").contains(status)) throw invalid();
        var order = switch (sort) {
            case "name","slug" -> Sort.by(sort);
            case "createdAt" -> Sort.by(sort).descending();
            default -> throw invalid();
        };
        var rows = apps.search(tenant,status,search.strip(),PageRequest.of(page,size,order.and(Sort.by("id"))));
        return new Listing(rows.stream().map(App::new).toList(),rows.getTotalElements(),page,size);
    }

    @Transactional(readOnly=true)
    public App get(StaffContext actor, UUID id) { return new App(app(actor,id,false,false)); }

    public App edit(StaffContext actor, UUID id, Edit input) {
        var a = app(actor,id,true,false);
        checkText(input.name());
        checkText(input.description());
        if (input.name()==null && input.description()==null || input.name()!=null && input.name().isBlank()) throw invalid();
        if (input.name()!=null) a.setName(input.name().strip());
        if (input.description()!=null) a.setDescription(input.description());
        audit(actor,id,"APPLICATION_UPDATED","APPLICATION",id);
        apps.flush();
        return new App(a);
    }

    public App status(StaffContext actor, UUID id, Status input) {
        var a = app(actor,id,true,false);
        if (!a.getStatus().equals(input.status())) {
            a.setStatus(input.status());
            if ("INACTIVE".equals(input.status()))
                customerSessions.revoke(a.getTenantId(),id,null,null,null,"APPLICATION_INACTIVE");
            audit(actor,id,"APPLICATION_"+input.status(),"APPLICATION",id);
            apps.flush();
        }
        return new App(a);
    }

    @Transactional(readOnly=true)
    public List<Key> keys(StaffContext actor, UUID id) {
        var a = app(actor,id,false,false);
        return keys.findByTenantIdAndApplicationIdOrderByCreatedAtDesc(a.getTenantId(),id)
                .stream().map(Key::new).toList();
    }

    private Optional<IntegrationKey> active(Application a,String kind) {
        return keys.findByTenantIdAndApplicationIdAndKindAndStatus(a.getTenantId(),a.getId(),kind,"ACTIVE");
    }

    private Issued generate(StaffContext actor, Application a, String kind, String label, Instant expiry, UUID from) {
        checkText(label);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (expiry!=null && (!expiry.truncatedTo(ChronoUnit.MICROS).isAfter(now)
                || expiry.isAfter(Instant.parse("9999-12-31T23:59:59Z")))) throw invalid();
        var key = new IntegrationKey();
        key.setTenantId(a.getTenantId());
        key.setApplicationId(a.getId());
        key.setKind(kind);
        key.setLabel(label);
        key.setNotBefore(now);
        key.setExpiresAt(expiry==null ? null : expiry.truncatedTo(ChronoUnit.MICROS));
        key.setRotatedFromId(from);
        String secret = credentials.generate(key);
        keys.saveAndFlush(key);
        audit(actor,a.getId(),"KEY_ISSUED","INTEGRATION_KEY",key.getId());
        return new Issued(new Key(key),secret);
    }

    public Issued issue(StaffContext actor, UUID id, Issue input) {
        var a = app(actor,id,true,true);
        if (active(a,input.kind()).isPresent()) throw conflict();
        return generate(actor,a,input.kind(),input.label(),input.expiresAt(),null);
    }

    private IntegrationKey retire(StaffContext actor, Application a, UUID keyId) {
        var k = keys.findLockedByTenantIdAndApplicationIdAndId(a.getTenantId(),a.getId(),keyId)
                .orElseThrow(ApplicationService::missing);
        if (!k.getStatus().equals("ACTIVE")) throw conflict();
        k.setStatus("REVOKED");
        customerSessions.revoke(a.getTenantId(),a.getId(),keyId,null,null,"KEY_REVOKED");
        k.setRevokedAt(clock.instant());
        keys.flush();
        audit(actor,a.getId(),"KEY_REVOKED","INTEGRATION_KEY",keyId);
        return k;
    }

    public Issued rotate(StaffContext actor, UUID id, UUID keyId, Rotation input) {
        var a = app(actor,id,true,true);
        var old = retire(actor,a,keyId);
        var result = generate(actor,a,old.getKind(),input==null || input.label()==null ? old.getLabel() : input.label(),
                input==null ? null : input.expiresAt(),keyId);
        audit(actor,id,"KEY_ROTATED","INTEGRATION_KEY",result.key().id());
        return result;
    }

    public void revoke(StaffContext actor, UUID id, UUID keyId) {
        var a = app(actor,id,true,true);
        if (retire(actor,a,keyId).getKind().equals("PUBLIC_WIDGET")) disable(actor,a);
    }

    private List<AllowedOrigin> allowed(Application a) {
        return origins.findByTenantIdAndApplicationIdAndStatusOrderByOrigin(a.getTenantId(),a.getId(),"ACTIVE");
    }

    @Transactional(readOnly=true)
    public List<Origin> origins(StaffContext actor, UUID id) {
        return allowed(app(actor,id,false,false)).stream().map(Origin::new).toList();
    }

    public Origin add(StaffContext actor, UUID id, OriginInput input) {
        var a = app(actor,id,true,false);
        String value = credentials.normalize(input.origin()).orElseThrow(ApplicationService::invalid);
        var o = origins.findByTenantIdAndApplicationIdAndOrigin(a.getTenantId(),id,value).orElseGet(AllowedOrigin::new);
        if (o.getId()!=null && o.getStatus().equals("ACTIVE")) throw conflict();
        o.setTenantId(a.getTenantId());
        o.setApplicationId(id);
        o.setOrigin(value);
        o.setStatus("ACTIVE");
        origins.save(o);
        audit(actor,id,"ORIGIN_ADDED","ALLOWED_ORIGIN",o.getId());
        return new Origin(o);
    }

    public void remove(StaffContext actor, UUID id, UUID originId) {
        var a = app(actor,id,true,false);
        var o = origins.findByTenantIdAndApplicationIdAndId(a.getTenantId(),id,originId)
                .filter(row -> row.getStatus().equals("ACTIVE")).orElseThrow(ApplicationService::missing);
        o.setStatus("INACTIVE");
        customerSessions.revoke(a.getTenantId(),id,null,originId,null,"ORIGIN_REMOVED");
        audit(actor,id,"ORIGIN_REMOVED","ALLOWED_ORIGIN",originId);
        if (allowed(a).isEmpty()) disable(actor,a);
    }

    private WidgetConfig config(Application a) {
        return widgets.findById(new WidgetConfig.IdPair(a.getTenantId(),a.getId())).orElseThrow();
    }

    private void disable(StaffContext actor, Application a) {
        var w = config(a);
        if (w.isEnabled()) {
            w.setEnabled(false);
            customerSessions.revoke(a.getTenantId(),a.getId(),null,null,null,"WIDGET_DISABLED");
            audit(actor,a.getId(),"WIDGET_DISABLED","WIDGET_CONFIG",a.getId());
        }
    }

    @Transactional(readOnly=true)
    public Widget widget(StaffContext actor, UUID id) {
        var w = config(app(actor,id,false,false));
        var theme = json.readTree(w.getTheme());
        return new Widget(w.getDisplayName(),w.getWelcomeMessage(),Map.of(
                "primaryColor",theme.get("primaryColor").asString(),"position",theme.get("position").asString()),w.isEnabled());
    }

    private void plain(String text) {
        checkText(text);
        if (text!=null && !text.matches("[\\p{L}\\p{M}\\p{N} .,!?'-]*")) throw invalid();
    }

    public Widget configure(StaffContext actor, UUID id, Widget input) {
        var a = app(actor,id,true,false);
        plain(input.displayName());
        plain(input.welcomeMessage());
        var theme = input.theme();
        if (theme.size()!=2 || theme.get("primaryColor")==null || !theme.get("primaryColor").matches("#[0-9A-Fa-f]{6}")
                || theme.get("position")==null || !Set.of("BOTTOM_LEFT","BOTTOM_RIGHT").contains(theme.get("position")))
            throw invalid();
        if (input.enabled() && (allowed(a).isEmpty() ||
                active(a,"PUBLIC_WIDGET").filter(k -> k.validAt(clock.instant())).isEmpty())) throw conflict();
        var w = config(a);
        w.setDisplayName(input.displayName());
        w.setWelcomeMessage(input.welcomeMessage());
        w.setTheme(json.writeValueAsString(theme));
        if (w.isEnabled() && !input.enabled())
            customerSessions.revoke(a.getTenantId(),id,null,null,null,"WIDGET_DISABLED");
        w.setEnabled(input.enabled());
        audit(actor,id,"WIDGET_UPDATED","WIDGET_CONFIG",id);
        return input;
    }
}
