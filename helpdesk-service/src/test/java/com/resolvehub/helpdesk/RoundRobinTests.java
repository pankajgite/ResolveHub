package com.resolvehub.helpdesk;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RoundRobinTests {
    final AssignmentStrategy strategy=new RoundRobinAssignmentStrategy();
    final AssignmentCandidate a=new AssignmentCandidate(new UUID(0,1),2,1);
    final AssignmentCandidate full=new AssignmentCandidate(new UUID(0,2),1,1);
    final AssignmentCandidate c=new AssignmentCandidate(new UUID(0,3),4,0);

    @Test void deterministicWrapAndSkip() {
        var agents=List.of(c,full,a);
        assertThat(strategy.next(agents,null)).contains(a);
        assertThat(strategy.next(agents,a.membershipId())).contains(c);
        assertThat(strategy.next(agents,c.membershipId())).contains(a);
        assertThat(strategy.next(List.of(full),null)).isEmpty();
        assertThat(strategy.next(List.of(),null)).isEmpty();
    }
}
