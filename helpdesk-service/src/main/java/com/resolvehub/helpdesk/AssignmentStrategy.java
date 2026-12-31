package com.resolvehub.helpdesk;

import java.util.*;
import org.springframework.stereotype.Component;

record AssignmentCandidate(UUID membershipId,int maxActiveTickets,int activeCount) {
    boolean available() { return activeCount < maxActiveTickets; }
}

interface AssignmentStrategy {
    Optional<AssignmentCandidate> next(List<AssignmentCandidate> eligible,UUID cursor);
}

@Component
class RoundRobinAssignmentStrategy implements AssignmentStrategy {
    public Optional<AssignmentCandidate> next(List<AssignmentCandidate> eligible,UUID cursor) {
        // Identity has already removed unavailable and structurally invalid agents.
        var sorted=eligible.stream().filter(AssignmentCandidate::available)
            .sorted(Comparator.comparing(a->a.membershipId().toString())).toList();
        return sorted.stream().filter(a->cursor==null || a.membershipId().toString().compareTo(cursor.toString())>0)
            .findFirst().or(()->sorted.stream().findFirst());
    }
}
