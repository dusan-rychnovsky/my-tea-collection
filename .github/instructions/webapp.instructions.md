---
applyTo: "webapp/**"
---

# Webapp

Spring/Java application with Thymeleaf, JPA, PostgreSQL, and Spring Security.
[pom.xml](../../webapp/pom.xml) owns versions; the existing [README](../../README.md#how-to) has
basic setup notes.

## Validation

Use the Maven wrapper from `webapp`: `.\mvnw.cmd` on Windows, `./mvnw` elsewhere.

- `.\mvnw.cmd clean verify` is the full gate: unit and integration tests, using in-memory H2;
  no Docker/database is required.
- `test` runs unit tests only. Test names select runners: `*Tests.java` for surefire,
  `integration/*IT.java` for failsafe.
- Always clean before trusting a full run: branch switches leave stale classes/reports in `target`.
- Every mainline change must be green and deployable; confirm full BUILD SUCCESS before committing
  to `main`. Feature branches may be temporarily red. CI builds with `-DskipTests`, so green CI
  is not proof of passing tests.
- For cross-platform failures, check `.\mvnw.cmd -v`: the configured Java compilation target does
  not select Maven's runtime JVM.

## Architecture and naming

- Shared model layers stay flat: `domain` and `persistence` contain all features' types. Behavior
  is feature-sliced: `tea` and `tastingnotes` own application/ingest/query packages; HTTP adapters
  belong to `tea.web`, including notes displayed on tea pages. Cross-cutting infrastructure stays
  shared. This deliberate model-versus-behavior split is not a packaging inconsistency.
- Domain objects enforce intrinsic state/value/reference-presence invariants without DB access or
  JPA entities. Application use cases resolve reference existence and global uniqueness, map, and
  persist. The owner is actor context, not a property of `Tea`. Domain/services throw rejections;
  adapters must report them, not silently discard them.
- Use constructor injection and existing 2-space indentation. Adapter/infrastructure classes carry
  role suffixes (`Controller`, `Repository`, `Entity`, `Mapper`); application use cases use bare
  imperative names, not `...Service`. Reserve that suffix for framework-contract implementations.
- Keep CQRS-style per-view read models separate from write aggregates. Query criteria/paging types
  belong with the read side, not HTTP adapters.
- SCOPE is intentional Mei Leaf terminology: Season, Cultivar, Origin, Picking, Elevation.
  Picking is unused here; preserve the remaining field order and name. Season absence is
  `Optional` in the write domain, JSON `"N/A"` at ingest, and nullable text in persistence.

## Domain and persistence contracts

- The database tea-type catalog/parent relationships are authoritative, not a hard-coded enum or
  subclass hierarchy. Use immutable domain snapshots, validate/expand selected types to ancestors,
  and persist expanded associations. Allow independent/broad selections; reparenting requires
  rebuild/reimport of existing associations.
- Notes have no domain ID; the command's user ID identifies the taster, not an import actor.
  Current ratings use each taster's latest tasting date. Same-date ties may be arbitrary, but
  write averages and read distributions must consume the same history order. Replace notes and
  update the materialized average atomically. Missing import files skip; `[]` clears.
- Images are optional but lists remain non-null. Never persist placeholder image rows; views use
  the shared placeholder when no main image exists.
- Slugs are globally unique. Canonical/Open Graph URLs must use configured `PublicBaseUrl`, never
  request hosts or forwarded headers. Production requires `APP_PUBLIC_BASE_URL`; tests use localhost.
- Console logs use Spring Boot's human-readable INFO defaults; opt into DEBUG through standard
  logging properties, never global SQL DEBUG. Log one request completion (5xx at ERROR); embedded
  Tomcat owns the stack trace for exceptions escaping request processing.

## Tests and pitfalls

- Cover changed code paths with both unit and integration tests. Unit tests use plain JUnit without
  Spring; integration tests use Spring Boot/MockMvc and `application-test.properties`.
  Follow [TeaViewIT](../../webapp/src/test/java/cz/dusanrychnovsky/myteacollection/integration/TeaViewIT.java)
  for import seeding and page assertions.
- Use real JPA entities for mapper/read-model fixtures; set generated IDs with
  `ReflectionTestUtils.setField`. Reserve Mockito for behavioral collaborators, not data-only mocks.
- H2 identity-reset DDL commits implicitly: reset integration tests run outside test transactions
  with a dedicated database and `@DirtiesContext`, not a DB shared by cached Spring contexts.
- `UploadTastingNotes` and `CreateUser` receive repository/entity scanning through `UploadNewTeas`;
  adding their own `@EnableJpaRepositories`/`@EntityScan` duplicates beans.

## Production/schema policy

- Git-held tea/note files are the source of truth. Incompatible DDL and brief downtime are accepted;
  do not add Flyway, Liquibase, incremental migrations, or a backfill CLI without changing this policy.
- Before destructive production work, test a restorable backup and rehearse the complete rebuild/
  import on disposable PostgreSQL. Stop concurrent writes; retain the backup until counts, unique
  non-null slugs, a known rating, canonical page, and legacy redirect checks pass. Restore on failure.
- Reset import deletes tasting notes and may leave an empty/partial dataset; imports commit per tea.
  Restore file-backed notes separately and resume partial imports without resetting. Rebuild order:
  recreate schema, apply JPA DDL, load seed data, create the import user, import teas, then import notes.
