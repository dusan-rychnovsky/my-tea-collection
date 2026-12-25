---
applyTo: "tools/scraper/**"
---

# Scraper

Scala 3/ZIO console app with product, collection-batch, and vendor-index modes.
Use `sbt "run --help"` for generated usage. Mail configuration lives in
[Gmail.scala](../../tools/scraper/src/main/scala/cz/dusanrychnovsky/myteacollection/scraper/notifications/Gmail.scala);
Windows setup, launcher, and tests live in [deploy/windows/](../../tools/scraper/deploy/windows/).
[build.sbt](../../tools/scraper/build.sbt) and [project/](../../tools/scraper/project/) own dependency
and build-tool versions.

## Validation

Run from `tools/scraper`:

- `sbt scalafmtAll scalafmtSbt` formats sources and build definitions.
- `sbt scalafmtCheckAll test` is the full formatting/test gate; live vendor tests require network.
- `sbt "testOnly -- -ignore-tags integration"` runs unit and offline HTTP/SMTP tests.
- `sbt "testOnly -- -tags integration"` runs live-network tests only.
- `sbt clean scalafmtCheckAll assembly` builds the standalone JAR and runs the full test suite.
- For deployment changes, set the `TEA_SCRAPER_TEST_JAR` environment variable to the assembled JAR
  and run `Invoke-Pester -Script '.\deploy\windows\Deployment.Tests.ps1'` in Windows PowerShell 5.1.

Use the existing `.scalafmt.conf`, not manual formatting conventions.

## Architecture and style

- Keep sources in `cz.dusanrychnovsky.myteacollection.scraper` and named subpackages. Prefer
  top-level functions and ZIO composition over OOP service/trait abstractions.
- Domain models are pure data, independent of parsing, workflows, rendering, and persistence.
  `Vendor` is a pure tag enum; `TeaType` carries only its hierarchical parent. Keep display names,
  host routing, and label vocabulary outside these enums, using exhaustive top-level matches.
- Mode workflows own vendor routing; vendor-specific extraction belongs in
  `parse/vendors/<vendor>/`, one vendor/mode parser per file. Tea and index support are independent.
  When adding vendors/types, update routing, rendering, and vocabulary; exhaustiveness cannot
  enforce host routes or vocabulary entries.
- Extraction and validation stay pure (`Either`, `Option`, or ordinary values). Vendor entry points
  are thin `ZIO.attempt(Jsoup.parse(...)).orDie` boundaries, lifting composed extraction once with
  `ZIO.fromEither`. JSoup types stay internal, never in domain models or public signatures.
- Reuse shared HTTP, URL, HTML, vocabulary, location, and season helpers. Single-vendor value
  parsing stays private beside its caller until another vendor needs it; do not put parsing
  factories on domain wrappers. Shared internal HTML helpers use `private[parse]`.
- Rendering owns canonical wire representations; JSON uses zio-json's AST, not hand-built escaping
  or domain codecs. Keep tea metadata separate from ordered image URLs; image downloading does not
  parse product HTML.
- CLI parsing is declarative ZIO CLI, with native argument ordering, case-sensitive options, and
  generated usage. Keep library directives/help types private; expose app-owned results/errors.
  Parsing never prints/exits. `Main` only dispatches and renders outcomes, never vendor values.
- Index discovery, processing, and checkpoints remain separate. `SeenTeas.withSeenTeas` exposes a
  scoped immutable URL snapshot and checkpoint effect, not storage paths. Keep persistence inside
  that module; do not introduce a speculative repository hierarchy.

## Errors and effects

- Domain errors are values, never thrown or subclasses of `Throwable`. Producers own their typed
  errors; functions return only actual errors, composed through unions, never broad `ScraperError`.
  That shared trait provides user-facing `message` rendering only.
- Translate expected library failures at HTTP/mail/filesystem/conversion boundaries. Unexpected
  JSoup construction failures and client startup failures remain defects via `.orDie`.
  Use native zio-http, not a JDK HTTP-client bridge; reject unsuccessful statuses before parsing.
- Preserve `Main.run`'s failure channel for a nonzero process exit. Returning `ExitCode.failure`
  as a successful effect exits zero. Diagnostics go to stderr, but default ZIO logs may share
  stdout with data; do not override runtime loggers merely to separate them.

## Contracts to preserve

- Preserve the webapp's `info.json` contract and canonical rendering shared with text mode.
  Optional metadata uses JSON `"N/A"` but is omitted in text; absent price remains `"N/A"` in both.
  Prices are exact non-negative `BigDecimal` CZK/g, rounded only when rendering to one decimal
  with `HALF_UP`. Single-product mode never downloads images.
- Keep one shared tea-type vocabulary, independent of rendering and vendors. Accept exactly one
  distinct type; unknown/ambiguous labels fail, never pick the first match. Location storage is
  least-specific-first, opposite wire order. Preserve visible blank components rather than
  silently filtering vendor typos. Missing optional metadata is not a parsing failure.
- Never guess full-size gallery URLs from thumbnails. Declared malformed data fails explicitly.
  For index category filtering, exclude non-tea categories only after observing their product URLs
  in the listing; unfamiliar categories remain eligible, not excluded by a tea allowlist.
- Index history is cumulative, vendor-independent, URL-only, and shared by runs in one working
  directory. Preserve absent/reappearing teas and URL-based identity despite title changes.
  Corrupt/unreadable history must fail, never reset. Hold the OS sidecar lock across discovery,
  processing, and checkpoints; use atomic same-directory replacement, never append/non-atomic
  fallbacks.
- Finish crawling every page before processing anything. Process new entries sequentially:
  notify all recipients when enabled, print `<name> <url>`, then checkpoint. Abort on first failure,
  retaining earlier checkpoints. A failed checkpoint may follow printed output or accepted mail;
  delivery is not exactly-once. All recipients share history; adding one does not replay seen teas.
  Scheduling/retries belong to the caller, not a background sender, queue, or outbox.
- Validate the complete batch index into typed records before fetching, including existing IDs:
  positive numerically unique IDs, nonempty titles, absolute HTTP(S) URLs. Reuse shared URL
  validation; vendor support is routing, not URL syntax. Skip existing numerical directories even
  without JSON, preserve indexed ID spelling, and leave the index/existing folders untouched.
  Stage JSON and all images under the root, then publish without replacing an existing path.
  Cleanup is best-effort across every staged file; report cleanup failures without masking the
  original failure. Continue per-tea failures, report a summary, then fail if any tea failed.
- Validate mail configuration before discovery. Use redacted `Config.Secret`, blocking Jakarta
  Mail effects, mandatory authenticated STARTTLS with certificate/hostname verification and bounded
  timeouts. Keep recipient addresses private with separate messages. Never expose credentials in
  arguments, committed files, SMTP debug logs, or chat. Use JSoup's DOM builder for HTML escaping;
  zio-http template encoding can alter query parameters in attributes.

## Testing and pitfalls

- Tests mirror production packages. Use fixed HTML and `TestClient.layer` for deterministic
  HTTP-to-filesystem tests; reserve `integration` tags and `withLiveClock` for real-network tests.
  Refresh removed/changed live fixtures rather than weakening deterministic parser coverage.
- SMTP tests use scoped loopback servers and scoped configuration, never real Gmail or developer
  credentials. Plaintext is allowed only in existing test seams, never production configuration.
  Reuse existing package-private sender/cleanup seams instead of permission or file-lock races.
- Serve raw fixture HTML with `Response(body = Body.fromString(html))`; `Response.html(htmlString)`
  escapes template text.
- Do not let IDE, sbt, or WSL compilers share outputs concurrently; pause competing compilation or
  use an isolated target. Run `sbt clean` after renaming top-level definitions/files to remove stale
  synthetic package classes. The unnamed package also breaks cold-cache test classloading.
- Preserve assembly's default service/resource merge handling. Never resolve arbitrary assembly
  conflicts by blindly taking the first file.
