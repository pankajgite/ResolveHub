# ResolveHub Helpdesk Service

[Phase 10B](../doc/phase10b.md) adds V2 and a scheduled worker. Apply
Identity V13 first. Set matching HELPDESK_INTERNAL_TOKEN values. Review
ASSIGNMENT_* in .env.example. Automatic assignment defaults off per application.

Java 21 · Spring MVC · port 8082. Start PostgreSQL and Identity first.
Create a separate resolvehub_helpdesk database and dedicated user. Copy
.env.example to .env here, fill in credentials and configure the same private
HELPDESK_INTERNAL_TOKEN in Identity. Generate it once with `openssl rand -hex 32`.
Keep both files local. Clear generic SPRING_DATASOURCE_* overrides before startup.
Never point this service at Identity. From this directory run
`mvn spring-boot:run`. Check `GET /actuator/health`. Flyway runs at startup.

See [setup and verification](../doc/phase10a.md),
[database design](../doc/database/Helpdesk.md) and the
[Postman collection](postman/Helpdesk.postman_collection.json).
