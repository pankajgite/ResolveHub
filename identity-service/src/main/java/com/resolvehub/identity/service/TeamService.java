package com.resolvehub.identity.service;

import com.resolvehub.identity.dto.Teams.*;
import com.resolvehub.identity.dto.response.StaffContext;
import com.resolvehub.identity.entity.*;
import com.resolvehub.identity.enums.TenantMembershipStatus;
import com.resolvehub.identity.enums.TenantStatus;
import com.resolvehub.identity.exception.ManagementError;
import com.resolvehub.identity.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional
public class TeamService {
    private final OrganizationService organizations;
    private final TeamDirectory directory;
    private final TeamAccess access;
    private final TeamRepository teams;
    private final TeamMemberRepository members;
    private final ApplicationRepository applications;
    private final ApplicationTeamRepository links;
    private final IdentityAuditLogRepository logs;
    private final Clock clock;
    @Value("${staff.capacity-limit}") private int limit;

    private static ManagementError conflict() { return new ManagementError(409,"TEAM_CONFLICT"); }
    private static ManagementError missing() { return new ManagementError(404,"RESOURCE_NOT_FOUND"); }
    private static ManagementError forbidden() { return new ManagementError(403,"FORBIDDEN"); }
    private static ManagementError invalid() { return new ManagementError(400,"INVALID_REQUEST"); }

    private UUID admin(StaffContext actor, boolean write, boolean mapping) {
        var org = organizations.authorize(actor,"TEAM_MANAGE",write,true);
        if (mapping) organizations.authorize(actor,"APPLICATION_MANAGE",false,true);
        return org.getId();
    }

    private Team find(UUID tenant,UUID team,boolean write) {
        return (write ? teams.findLockedByTenantIdAndId(tenant,team) : teams.findByTenantIdAndId(tenant,team))
                .orElseThrow(TeamService::missing);
    }

    private void audit(StaffContext actor,UUID team,String action,UUID member,UUID app) {
        logs.save(new IdentityAuditLog(actor.organizationId(),actor.staffId(),action,
                member==null ? "TEAM" : "TEAM_MEMBER",member==null ? team : member,clock.instant(),app,
                member==null ? null : team));
    }

    private static void page(int page,int size) {
        if (page<0 || size<1 || size>100) throw invalid();
    }

    @Transactional(readOnly=true)
    public Page<Summary> list(StaffContext actor, int page,int size,String search,String status) {
        UUID tenant = admin(actor,false,false);
        page(page,size);
        if (search.length()>120 || search.indexOf(0)>=0 || !Set.of("ACTIVE","INACTIVE","").contains(status)) throw invalid();
        return directory.list(tenant,page,size,search,status);
    }

    @Transactional(readOnly=true)
    public Summary get(StaffContext actor,UUID team) {
        return directory.one(admin(actor,false,false),team);
    }

    public Summary create(StaffContext actor, Create input) {
        UUID tenant = admin(actor,true,false);
        if (input.name().indexOf(0)>=0) throw invalid();
        if (teams.existsByTenantIdAndSlug(tenant,input.slug())) throw conflict();
        var t = new Team();
        t.setTenantId(tenant);
        t.setName(input.name().strip());
        t.setSlug(input.slug());
        teams.saveAndFlush(t);
        audit(actor,t.getId(),"TEAM_CREATED",null,null);
        return directory.one(tenant,t.getId());
    }

    public Summary edit(StaffContext actor,UUID team,String name,String status) {
        UUID tenant = admin(actor,true,false);
        var t = find(tenant,team,true);
        if (name!=null) {
            if (name.indexOf(0)>=0) throw invalid();
            t.setName(name.strip());
        } else t.setStatus(status);
        audit(actor,team,status==null ? "TEAM_UPDATED" : "TEAM_"+status,null,null);
        teams.flush();
        return directory.one(tenant,team);
    }

    private boolean reader(StaffContext actor,UUID team,boolean mapping) {
        find(actor.organizationId(),team,false);
        if (actor.roles().contains("ORG_ADMIN") && actor.permissions().contains("TEAM_MANAGE")
                && (!mapping || actor.permissions().contains("APPLICATION_MANAGE"))) {
            admin(actor,false,mapping);
            return true;
        }
        if (!access.permits(actor.organizationId(),team,actor.membershipId(),
                mapping ? "TEAM_READ" : "TEAM_ROSTER_READ")) throw forbidden();
        return false;
    }

    @Transactional(readOnly=true)
    public Page<Member> roster(StaffContext actor,UUID team,int page,int size) {
        page(page,size);
        return directory.roster(actor.organizationId(),team,page,size,reader(actor,team,false));
    }

    private boolean eligible(TenantMembership m) {
        return m.getStatus()==TenantMembershipStatus.ACTIVE && OrganizationService.eligible(m.getStaffUser())
                && m.getTenant().getStatus()==TenantStatus.ACTIVE;
    }

    public void member(StaffContext actor,UUID team,UUID member,Assignment input) {
        UUID tenant = admin(actor,true,false);
        var t = find(tenant,team,true);
        var m = organizations.lockMember(tenant,member);
        var key = new TeamMember.Id(tenant,team,member);
        var existing = members.findById(key);
        var row = existing.orElseGet(TeamMember::new);
        boolean assigned = existing.isPresent() && "ACTIVE".equals(row.getStatus());
        if (input==null) {
            if (!assigned) throw missing();
            row.setStatus("INACTIVE");
            audit(actor,team,"TEAM_MEMBER_REMOVED",member,null);
            return;
        }
        if (!eligible(m) || !"ACTIVE".equals(t.getStatus())) throw conflict();
        if (new HashSet<>(input.roles()).size()!=input.roles().size()
                || !Set.of("TEAM_LEAD","SUPPORT_AGENT").containsAll(input.roles())) throw invalid();
        row.setTenantId(tenant);
        row.setTeamId(team);
        row.setMembershipId(member);
        row.setStatus("ACTIVE");
        members.saveAndFlush(row);
        directory.replace(tenant,team,member,input.roles());
        audit(actor,team,assigned ? "TEAM_ROLES_REPLACED" : "TEAM_MEMBER_ASSIGNED",member,null);
    }

    @Transactional(readOnly=true)
    public List<Resource> applications(StaffContext actor,UUID team) {
        return directory.mapped(actor.organizationId(),team,false,reader(actor,team,true));
    }

    @Transactional(readOnly=true)
    public List<Resource> mappedTeams(StaffContext actor,UUID app) {
        UUID tenant = admin(actor,false,true);
        applications.findByTenantIdAndId(tenant,app).orElseThrow(TeamService::missing);
        return directory.mapped(tenant,app,true,true);
    }

    public void map(StaffContext actor,UUID team,UUID app,boolean add) {
        UUID tenant = admin(actor,true,true);
        var t = find(tenant,team,true);
        var a = applications.findLockedByTenantIdAndId(tenant,app).orElseThrow(TeamService::missing);
        var row = links.findById(new ApplicationTeam.Id(tenant,app,team)).orElseGet(ApplicationTeam::new);
        if (add) {
            if (!"ACTIVE".equals(t.getStatus()) || !"ACTIVE".equals(a.getStatus())) throw conflict();
            if (row.getTeamId()!=null && "ACTIVE".equals(row.getStatus())) return;
            row.setTenantId(tenant);
            row.setApplicationId(app);
            row.setTeamId(team);
            row.setStatus("ACTIVE");
            links.save(row);
        } else {
            if (row.getTeamId()==null || !"ACTIVE".equals(row.getStatus())) throw missing();
            row.setStatus("INACTIVE");
        }
        audit(actor,team,add ? "APPLICATION_MAPPED" : "APPLICATION_UNMAPPED",null,app);
    }

    @Transactional(readOnly=true)
    public List<Mine> mine(StaffContext actor) {
        return access.mine(actor.organizationId(),actor.membershipId());
    }

    private Availability view(TenantMembership m) {
        return new Availability(m.isAvailable(),m.getMaxActiveTickets(),limit);
    }

    public Availability self(StaffContext actor,Boolean available) {
        organizations.lockTenant(actor.organizationId());
        var m = organizations.lockMember(actor.organizationId(),actor.membershipId());
        if (!eligible(m) || !m.getStaffUser().getId().equals(actor.staffId())) throw forbidden();
        return available==null ? view(m) : availability(actor,m,available);
    }

    public Availability update(StaffContext actor,UUID id,Boolean available,Integer capacity) {
        UUID tenant = organizations.authorize(actor,"STAFF_MANAGE",true,true).getId();
        var m = organizations.lockMember(tenant,id);
        if (available!=null) return availability(actor,m,available);
        if (id.equals(actor.membershipId())) throw forbidden();
        if (capacity!=null && (capacity<0 || capacity>limit)) throw invalid();
        if (!eligible(m)) throw conflict();
        m.setMaxActiveTickets(capacity);
        organizations.audit(tenant,actor.staffId(),"CAPACITY_UPDATED",id);
        if (m.isAvailable() && (capacity==null || capacity==0)) return availability(actor,m,false);
        return view(m);
    }

    private Availability availability(StaffContext actor,TenantMembership m,boolean available) {
        if (available && (!eligible(m) || m.getMaxActiveTickets()==null || m.getMaxActiveTickets()<=0)) throw conflict();
        m.setAvailable(available);
        organizations.audit(actor.organizationId(),actor.staffId(),available ? "STAFF_AVAILABLE" : "STAFF_UNAVAILABLE",m.getId());
        return view(m);
    }
}
