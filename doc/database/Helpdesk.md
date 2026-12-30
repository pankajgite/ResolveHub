# Helpdesk database design · Phase 10A

Helpdesk owns resolvehub_helpdesk. Give its runtime user privileges only on
this database. Identity UUIDs are external identifiers without cross-service
foreign keys. Flyway V1 is independent of Identity V12. Hibernate validates the
category entity. Ticket SQL uses Spring JDBC in the same managed transaction.

```mermaid
erDiagram
    TICKET_CATEGORIES ||--o{ TICKETS : classifies
    TICKETS ||--|{ TICKET_STATUS_HISTORY : records
    TICKETS ||--o| IDEMPOTENCY_KEYS : remembers
    TICKET_REFERENCE_COUNTERS ||..o{ TICKETS : numbers
    TICKETS ||..o{ OUTBOX_EVENTS : emits
```

Solid lines use composite foreign keys including tenant and application.
The idempotency reference also includes the customer. Dotted lines are
logical relationships. The counter belongs to an application and the outbox
supports independently retained aggregate events.

- ticket_categories stores versioned metadata and a unique slug per application.
  Deactivation preserves existing references. Details show the current category name.
- tickets uses UUIDs as primary keys. Display references are unique within an
  application. Customer, category, status, priority and chronological indexes
  include tenant and application. Lists order by creation descending then UUID.
- ticket_status_history stores the initial CUSTOMER actor UUID, time and OPEN
  transition from null. Customer responses omit actor IDs and remarks.
- ticket_reference_counters holds the next number. INSERT ON CONFLICT and
  SELECT FOR UPDATE serialize requests even for an application's first ticket.
- idempotency_keys stores the CREATE operation, key, SHA-256 digest, owner,
  scope, result and timestamp. Records have no automatic expiration.
- outbox_events holds UUID event and aggregate IDs, versioned JSONB payload,
  scope, timestamps, state and retry metadata. Publication is deferred.

Creation locks the counter, checks idempotency, locks the scoped category,
advances the counter and persists the four related records. Category writes
lock only the category. PostgreSQL READ COMMITTED lets a waiting duplicate
observe the committed result on the next statement. All writes roll back
together. The application lock limits throughput per application. Use
bounded queues or revisit contention before high-volume deployment.
