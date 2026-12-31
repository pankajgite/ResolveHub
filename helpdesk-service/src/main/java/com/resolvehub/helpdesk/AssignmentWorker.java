package com.resolvehub.helpdesk;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

@Component
@EnableScheduling
@ConditionalOnProperty(name="assignment.enabled",havingValue="true")
@lombok.RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
class AssignmentWorker {
    private final TicketAssignmentService assignments;
    @Value("${assignment.batch}") int batch;

    @Scheduled(fixedDelayString="${assignment.poll-ms}")
    void poll() {
        for(String status:java.util.List.of("OPEN","ASSIGNED")) {
            for(var key:assignments.due(status,Math.clamp(batch,1,100))) {
                try { assignments.process(key); }
                catch(RuntimeException failure) {
                    log.warn("Assignment transaction failed for ticket {} ({})",key.id(),failure.getClass().getSimpleName());
                }
            }
        }
    }
}
