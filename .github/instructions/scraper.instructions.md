---
applyTo: "tools/scraper/**"
---

# Scraper

Scala 3 + ZIO console app. Downloads a tea product page from a supported e-shop, parses its tea info and image URLs, and prints the key fields (`title`, `name`, `description`, `types`, `vendor`, `url`, `origin`, `cultivar`, `season`, `elevation`, `price`, `brewingInstructions`, `inStock`). Single-URL mode ignores image URLs and defaults to `--format=json`; `--format=text` selects the original plain text output. Batch mode (`--batch <rootDir>`) scrapes missing teas from a collection index and writes JSON files and downloads images instead. JSON matches `teas/<id>/info.json`: `types` is a sorted string array, `inStock` is a boolean, and the remaining scraped fields are strings. Missing optional metadata (`origin`/`cultivar`/`season`/`elevation`) is `"N/A"` in JSON and omitted in text. The `price` field is CZK per gram, rendered to one decimal place in both formats, or `"N/A"` when unavailable. Meetea derives it from the 50 g package; Mei Leaf pricing is not implemented yet. JSON also includes an empty `tags` array, since collection-specific tags aren't scraped. Image URLs aren't included in JSON or text. Required placeholder fields (`brewingInstructions`/`description`) may still be `"N/A"` while parsing isn't implemented yet.

Index mode (`--index <url>`) discovers previously unseen teas from a vendor listing without scraping the product pages. It extracts each displayed product title and URL, prints one `<name> <url>` record per line with no prefix, remembers cumulative URL history in the process working directory, and currently supports Meetea. Logs may share stdout.

## Stack

Scala 3.8.3 · ZIO 2.1.22 · zio-cli 0.7.4 · zio-http 3.0.1 · zio-json 0.7.45 · JSoup 1.18.1 · Angus Mail 2.0.5 (Jakarta Mail) · sbt 1.11.5

sbt-assembly 2.5.0 builds the standalone runtime JAR. Windows deployment uses Windows PowerShell 5.1 and Task Scheduler; its script tests use the installed Pester 3.4.0.

Offline HTTP integration tests use zio-http-testkit (test scope only).
Offline SMTP/TLS integration tests use GreenMail 2.1.18 (test scope only), with its bundled mail implementation excluded so tests use the production Angus Mail provider.

## Supported vendors

| Enum case        | Display name | Host              | Tea parser                             | Index parser                            |
| ---------------- | ------------ | ----------------- | -------------------------------------- | --------------------------------------- |
| `Vendor.MeiLeaf` | `Mei Leaf`   | `meileaf.com`     | `parse/vendors/meileaf/TeaParser.scala` | Not supported                           |
| `Vendor.Meetea`  | `Meetea`     | `store.meetea.cz` | `parse/vendors/meetea/TeaParser.scala`  | `parse/vendors/meetea/IndexParser.scala` |

`Vendor` itself (in `domain/Vendor.scala`) is a pure tag enum — no `displayName`, no `host`, no methods. Display names live in `renderVendor` (in `render/TeaInfo.scala`). The product-page pipeline is `scrapeTea(url): ZIO[Client, HttpError | ParseError | UnsupportedVendorError, TeaListing]` in `modes/tea/TeaScraper.scala`. `TeaListing(info: TeaInfo, imageUrls: List[URL])` keeps tea metadata separate from the ordered image URLs. Both vendors extract full-size image URLs. Mode entry points match on `url.host` and dispatch directly to vendor parsers; there is no intermediate `selectVendor` step. Index routing is independent: a vendor supported by tea mode can still fail explicitly with `UnsupportedIndexVendorError` in index mode.

## Package layout

Everything lives under `cz.dusanrychnovsky.myteacollection.scraper`. Mode workflows live in `modes/`; vendor-specific extraction belongs to parsing under `parse/vendors/`:

- `domain/` — `TeaListing`, `TeaInfo`, `TeaIndexEntry(title: Title, url: URL)`, `TeaIndexPage(teas, nextPage)`, `TeaType`, `Vendor`, `Season` + `SeasonName` + `Month`, plus opaque-type wrappers `Title`, `Name`, `Description` (over `String`), `Elevation` (over `Int`), `Location` (over `::[String]`, i.e. non-empty `List[String]`), and `PricePerGram` (over `BigDecimal`, non-negative CZK/g). Each lives in its own file. Pure data. No dependency on parsing, modes, vendors, or rendering. Index entries carry the displayed product title, not `TeaInfo.name`'s product subtitle.
- `render/` — `OutputFormat` (pure tag enum: `Json`, `Text`) and the pure rendering helpers (`renderTeaInfo(info, format)`, `renderTeaType`, `renderVendor`, `renderSeason`) in `TeaInfo.scala`. Both formats share the canonical vendor/type/season/location/elevation strings. JSON is encoded with zio-json's AST, not hand-built escaping or domain codecs. `Images.scala` owns the effectful `downloadImages(urls, directory): ZIO[Client, ImageError, Unit]` and co-locates `ImageError`; it downloads and writes numbered image files, never parses product HTML.
- `parse/` — shared `Fetcher` (co-locates `HttpError`), `HtmlParsing` (co-locates `ParseError` and JSoup extraction/image URL helpers), `UrlParsing` (`parseHttpUrl` and `UrlError`), `TeaTypeVocabulary` (`lookupTeaType`), `LocationParsing` (`parseLocation`), and `SeasonParsing` (`parseSeason`, enum-name lookups, and extra language vocabulary). HTTP fetch and parsing primitives, with vendor-specific extraction in subpackages; vendor routing stays in mode workflows. Internal HTML helpers shared with vendor parsers have `private[parse]` visibility.
- `parse/vendors/<vendor>/` — vendor-specific extraction: `TeaParser.scala` exposes `parseMeeteaTea` or `parseMeileafTea`; Meetea's `IndexParser.scala` exposes `parseMeeteaIndex`. Parsers depend on shared parsing helpers and pure domain models, never mode workflows or persistence.
- `notifications/` — `Gmail.scala` owns local Gmail configuration, redacted app-password handling, titled HTML message construction, and blocking authenticated SMTP delivery. Messages use `Meetea: <title>` as the subject and an HTML link with that title and product URL in the requested greeting/signature. JSoup's DOM builder escapes text and attributes; never insert untrusted titles or URLs as raw HTML. `NotificationConfigError` and `MailError` live beside their producers. Production delivery uses `smtp.gmail.com:587`, mandatory STARTTLS, certificate/hostname verification, and bounded connection/read/write timeouts. No custom SMTP protocol implementation, background sender, retry loop, or outbox.
- `modes/tea/` — `TeaScraper.scala` routes a product URL to fetching and tea parsing; co-locates `UnsupportedVendorError`.
- `modes/batch/` — `BatchMode.scala` owns `scrapeBatch`, collection-index validation, numerical-ID discovery, and staged JSON/image publication; co-locates `IndexError`, `FileError`, and `BatchError`. Reuses `scrapeTea`.
- `modes/index/` — `IndexMode.scala` owns the three-stage `runIndexMode` pipeline: discover new title/URL entries, process each tea inline (optional notification, then `<name> <url>` console output), checkpoint each successful URL. Its package-private sender overload supports tests without real email. `IndexScraper.scala` exposes `scrapeIndex(url, seen)` returning `List[TeaIndexEntry]` and owns vendor routing, full pagination traversal, cycle detection and filtering against the supplied processed-URL snapshot; it never notifies, prints or writes state. Deduplication and processed identity remain URL-based even when titles differ. `UnsupportedIndexVendorError` lives there. `SeenTeas.scala` exclusively owns history paths, loading, locking, initialization and atomic checkpoint writes, with co-located `StateError`. Its scoped `withSeenTeas` boundary gives the orchestrator only an immutable seen-URL snapshot and a per-URL checkpoint effect, not file paths or storage implementation details.
- (root) — `Cli.scala` owns argument definitions, `parseArgs`, generated usage, `CliArgs` (`SingleUrl`, `Batch`, `Index`), `CliResult`, and `ArgError`. Its boundary exposes only app-owned outcomes, not ZIO CLI types. `Main.program(args, workDir = Path.of("."))` dispatches modes and prints their output; the explicit working-directory parameter allows isolated filesystem integration tests without changing process-wide properties. `run` supplies the real HTTP client and prints diagnostics to stderr while preserving failures for a nonzero process exit. ZIO runtime logging uses its defaults and may share stdout with data; index discoveries are `<name> <url>` lines. `Main` never sees a `Vendor` value or builds usage documentation.
- `deploy/windows/` — `Configure-TeaScraper.ps1` saves per-user DPAPI-encrypted Gmail credentials and registers an hourly interactive-user task; `Run-TeaScraper.ps1` launches the installed standalone JAR with independent production state and UTF-8 logs. Deployment scripts contain no personal addresses or secrets. `Deployment.Tests.ps1` covers configuration, scheduling, launcher exit codes, logging and credential handling without registering real tasks or sending email.

## Running

URLs need a scheme. Positional URLs point at product pages; `--index` takes a vendor listing URL. Quote the whole sbt command so your shell doesn't split args:

```
sbt "run https://meileaf.com/tea/tea-jtic/"
sbt "run --format=json https://store.meetea.cz/shu-puer/esence-2014/"
sbt "run --format=text https://meileaf.com/tea/tea-jtic/"
sbt "run --batch ..\..\teas"
sbt "run --index https://store.meetea.cz/novinky/"
sbt "run --index https://store.meetea.cz/novinky/ --notify"
sbt "run --help"
```

Both `--format=json` / `--format=text` and `--format json` / `--format text` are accepted. Options must precede the URL, following ZIO CLI's native ordering. Omitting the option selects JSON. Option names and format values are case-sensitive. Unknown formats, missing values, duplicate format options, unknown options, and extra positional arguments fail explicitly, with a diagnostic and generated usage printed to stderr. `--help` / `-h` prints generated usage to stdout without scraping and succeeds; other built-in commands aren't supported. sbt and ZIO may also write logs to stdout; only the scraper's printed tea document is JSON.

### Index mode

Run `--index <url>` (or `--index=<url>`) with an absolute HTTP(S) listing URL. It cannot be combined with a positional product URL, `--batch`, or `--format`. Only Meetea is supported initially.

- Parse product name links inside `#products .product`, not navigation, images, or recommended products. Extract each link's nonempty displayed text as `Title`, including inline text and decoded HTML entities. Resolve relative URLs, require the same origin, remove query strings/fragments, and deduplicate by URL in listing order, retaining the first title. Missing/empty declared product titles fail explicitly. Exclude product URLs whose leading category belongs to Meetea's explicit `nonTeaCategories` set, currently only `keramika` and `talirky-pod-konvicku`. Add an exclusion only after observing non-tea product URLs using that category in the index listing; do not infer exclusions from navigation, maker pages, or the full catalog taxonomy. Ignore category-only links. Include unfamiliar categories rather than requiring a tea-category allowlist, so new tea families and producer collections are not silently missed. A new non-tea category may initially produce false positives until observed and explicitly excluded.
- Follow next-page links, preserve pagination query parameters, reject off-origin links, ambiguous next pages, and cycles. A listing with zero teas is valid; missing listing markup or malformed declared links is an explicit parsing failure.
- Print all currently listed teas on the first run, one `<displayed-product-name> <absolute-product-url>` record per line with no prefix. Later runs print only URLs never seen before, including when a previously seen tea leaves and re-enters the listing or changes title. Do not fetch product pages or images.
- Persist cumulative, vendor-independent URL history in UTF-8/LF `.scraper-seen-teas.txt` in the process working directory, shared by every index URL run there. Store plain URLs without product titles; existing history requires no migration. Preserve history for teas absent from the latest crawl. Missing history means an empty history; corrupt or unreadable history fails explicitly, never resets silently.
- Use the persistent `.scraper-seen-teas.lock` sidecar with an OS file lock across discovery, processing and checkpoints to prevent competing runs from processing the same URLs. A busy lock fails explicitly; the file's presence alone does not mean it is locked. `SeenTeas` replaces history atomically via a temporary file in the same directory and cleans the temporary file afterward. Keep checkpoint details inside that module; do not append records or fall back to a non-atomic write.
- Crawl every page successfully and determine new entries before processing anything. For each new tea, process it (optional titled notification, then `<name> <url>` output), then checkpoint its URL. Abort on the first failure; earlier checkpoints remain, while the current tea is not recorded if its processing or checkpoint fails. A checkpoint failure can therefore occur after that tea's console line was printed. No new teas means no discovery records and success. `Main.run` renders diagnostics to stderr, while ZIO's default runtime logs may share stdout. Hourly scheduling belongs to the caller/cron; use a stable working directory and retain history. Optional Gmail delivery is described below.

### Gmail notifications

Add `--notify` to index mode to send one private email to each configured recipient per new tea. Enabling notifications is rejected without `--index`; other modes never require mail configuration. Omitting it preserves the normal index behavior. Both modes print `<name> <url>` records.

The subject is `Meetea: <displayed-product-name>`. The UTF-8 HTML body reads:

```text
Hi,

just letting you know that Meetea just published a new tea: <tea link>.

Kind regards,
Dušan
```

The link text is the displayed product name and its target is the product URL. Names and URLs are HTML-escaped using JSoup's DOM builder, not interpreted as markup. Do not use zio-http 3.0.1's template encoder here: its ampersand encoding can change query parameters inside HTML attributes.

Configure these environment variables locally:

| Variable | Meaning |
| -------- | ------- |
| `TEA_GMAIL_ADDRESS` | Gmail account used for SMTP authentication and the From address. |
| `TEA_GMAIL_APP_PASSWORD` | Gmail app password, not the normal account password. Spaces in the displayed app password are ignored. |
| `TEA_NOTIFY_TO` | Required comma-separated recipient addresses, e.g. `me@example.com,friend@example.com`. At least one is required; missing, empty, or invalid entries fail explicitly. Duplicates are removed in order, and there is no sender-address fallback. A single address is a one-element list; commas always separate recipients. |

Enable [Google 2-Step Verification](https://support.google.com/accounts/answer/185833) and create an [app password](https://myaccount.google.com/apppasswords) once in your normal browser. No interactive sign-in, verification code, or approval is required on each cron run. If Google revokes the app password, including after an account-password change, generate a replacement and update local configuration. App passwords may be unavailable for accounts with Advanced Protection or other account restrictions.

Never put credentials in command-line arguments, committed files, debug SMTP logs, or chat. For cron, load the variables from a private file outside the repository (owner-readable only) or an OS credential store through your wrapper. The app reads its process configuration; it does not load `.env` files. Cron does not automatically inherit interactive shell exports or SDKMAN setup, so configure its environment and executable paths explicitly.

Delivery is deliberately blocking and fail-fast:

- Validate configuration before fetching the index or changing history.
- Crawl every page successfully before sending anything. Ignore URLs already in the existing seen-history file; enabling notifications does not resend previously seen teas.
- Hold the history lock across all three stages. Process new teas sequentially: send a separate email to every recipient, print the console line only after all submissions succeed, then checkpoint the URL through `SeenTeas`. Each email contains only its recipient in `To`. The SMTP connection is reused for that tea's sequential sends. Any failure aborts immediately with a nonzero exit; earlier completed tea checkpoints remain, and failed/unattempted teas remain unseen.
- All recipients share the same URL-only history, not separate per-recipient checkpoints. If one recipient received an email before a later recipient's submission failed, the next poll can send that tea to all recipients again. Adding a recipient does not replay already-seen teas.
- There is no queue or internal retry. The next cron run can retry unseen teas only if they are still in the listing. An SMTP acceptance followed by a crash or history-write failure can cause a duplicate on a later run; email delivery and the local file cannot be committed atomically. SMTP acceptance is the blocking success boundary; delayed bounces or spam-folder placement cannot retroactively fail a completed run.
- Print each `<name> <url>` result during processing, after its notification succeeds and before its URL checkpoint. On a later failure, earlier results have already been printed. Gmail accepting a message is not a guarantee of inbox placement.

The private sender overload allows local SMTP tests; production host, port, authentication, and TLS requirements are not user-disableable settings. Passwords use ZIO's redacted `Config.Secret`. JavaMail operations run at the blocking-effect boundary and translate failures into `MailError`, with authentication diagnostics that do not echo credentials.

### Standalone packaging and Windows scheduling

From `tools/scraper`, build with:

```text
sbt clean scalafmtCheckAll assembly
```

`assembly` runs the full scraper test suite and creates `target/scala-3.8.3/tea-scraper.jar` with the main class and runtime dependencies. Unlike ordinary `package`, it can run directly:

```text
java -jar tea-scraper.jar --help
```

Java 17 or newer must be installed; the JAR is not a native executable and does not bundle a JVM. The assembly discards library module descriptors because it runs on the classpath, concatenates Netty version metadata, and retains the plugin's default handling for service registrations and other resources. Do not resolve arbitrary merge conflicts by blindly taking the first file.

Pause competing IDE compilation, or build to an isolated output directory from the sbt shell:

```text
set target := baseDirectory.value / "target" / "production-build"
clean
assembly
```

That variant writes the JAR under `target/production-build/scala-3.8.3/`.

Install the JAR and the two runtime scripts in a user-local folder, rather than requiring administrator access to Program Files. For example, in PowerShell from `tools/scraper`:

```powershell
$app = Join-Path $env:LOCALAPPDATA 'Programs\MyTeaCollectionScraper'
New-Item -ItemType Directory -Force -Path $app | Out-Null
Copy-Item -LiteralPath '.\target\scala-3.8.3\tea-scraper.jar' -Destination $app
Copy-Item -LiteralPath '.\deploy\windows\Configure-TeaScraper.ps1', '.\deploy\windows\Run-TeaScraper.ps1' -Destination $app
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "$app\Configure-TeaScraper.ps1" -Sender 'sender@gmail.com' -Recipients 'recipient@gmail.com'
```

Enter the sender account's app password in that local window's secure prompt, never in command arguments or chat. The script resolves and stores an absolute Java executable path; `-JavaPath` can select another installation. It refuses to overwrite an unrelated scheduled task with the same name.

Production files are separate from development/IntelliJ:

| Location | Contents |
| -------- | -------- |
| `%LOCALAPPDATA%\Programs\MyTeaCollectionScraper` | Installed JAR and runtime scripts. |
| `%LOCALAPPDATA%\MyTeaCollectionScraper\mail.clixml` | Encrypted Gmail credential, comma-separated recipients, and Java executable path. |
| `%LOCALAPPDATA%\MyTeaCollectionScraper\state` | Production working directory and URL-only seen-tea history. |
| `%LOCALAPPDATA%\MyTeaCollectionScraper\logs` | Daily UTF-8/LF stdout/stderr logs with exit status. |

The password is encrypted for the configuring Windows user on that machine. Do not commit the configuration, copy it between users/machines, or reuse IntelliJ's test-state directory. Reconfigure locally after a password change or moving machines. The first production poll starts with independent empty history and can notify every currently discovered entry.

The Windows setup's `-Recipients` string accepts the same comma-separated addresses as `TEA_NOTIFY_TO`, e.g. `-Recipients 'me@gmail.com,friend@example.com'`. The stored field is also `Recipients`; there is no legacy alias or singular-field fallback. Migrate existing local configurations before updating the launcher. Standard PowerShell unique-prefix parameter abbreviations still apply. The launcher passes the recipients string to the app without creating per-recipient state.

The task is named `MyTeaCollectionScraper`. It starts at the next whole hour and repeats every hour while that user is logged in, including when the screen is locked. It does not require a Windows password and does not run while logged out or powered off. It does not force the PC awake; `StartWhenAvailable` enables catch-up after missed schedules when possible. Overlapping task invocations are ignored; the app's state lock also protects against competing manual runs. No extra mail retries are introduced.

For a manual production poll, run the installed `Run-TeaScraper.ps1 -Notify`, or use `Start-ScheduledTask -TaskName MyTeaCollectionScraper`. Inspect the dated logs and `Get-ScheduledTaskInfo -TaskName MyTeaCollectionScraper` for failures. `Run-TeaScraper.ps1 -Help` checks the installed runtime without sending email. Windows scheduler launchers load their own protected configuration and set mail variables only for the Java child process; they do not depend on interactive shell exports, SDKMAN, or the source checkout.

### Batch mode

Run `--batch <rootDir>` (or `--batch=<rootDir>`) with an existing collection directory; relative paths are resolved from the working directory. The example above assumes execution from `tools/scraper` on Windows. Quote paths containing spaces inside the sbt command, e.g. `sbt 'run --batch "C:\tea collection\teas"'` in PowerShell. A product URL and `--format` cannot be combined with `--batch`: files are always JSON.

- Read UTF-8 `rootDir/index.txt`. Every nonblank row must contain all three columns: `<ID> <title> <URL>`. IDs must be positive and unique numerically (`01` and `1` are duplicates); titles must be non-empty and may contain spaces; URLs must be absolute HTTP(S) URLs with a host. Validate the entire index before scraping, including records whose folders already exist. There are no exceptions for historical URL-less rows.
- Skip every valid indexed ID that already has a directory, even if that directory has no `info.json`. Directory IDs are compared numerically, so `01` also matches `1`. Non-numerical directories are ignored.
- Scrape all missing IDs sequentially in index order, including gaps before existing IDs, and create folders using the ID spelling in the index (preserving leading zeros). Use the scraped title; print mismatches with the indexed title as warnings to stderr. Do not modify the index or existing folders.
- Write UTF-8/LF `info.json` and download all images into a temporary folder under the root, then move the complete folder into place without replacing an existing path. Images are downloaded sequentially in list order as `01.ext`, `02.ext`, etc. Require a successful HTTP status and a supported image `Content-Type`. Choose the first extension from zio-http's `MediaType.fileExtensions` for that content type (`image/jpeg` uses `jpeg`), independent of the URL suffix; extensionless URLs are supported too. An empty image list writes only JSON.
- On failure, attempt to remove every staged file and the staging folder, including partially downloaded images. Continue cleanup after individual deletion failures and report the collected failures separately without replacing the original tea failure or aborting the batch; unpublished IDs remain eligible on the next run even if a staging folder could not be removed.
- Report individual HTTP, vendor, HTML-parsing, image-download, and write failures to stderr and continue with the remaining teas. Print a scraped/skipped/failed summary, then fail the run if any teas failed. Missing columns, invalid IDs/titles/URLs, duplicate IDs, or an unreadable index/root fail before scraping.

Or use the sbt shell, where no quoting is needed:

```
sbt
> run https://meileaf.com/tea/tea-jtic/
```

## Testing

Tests hitting real vendor URLs live in `src/test/scala/` alongside unit tests and offline HTTP integration tests. Only live-network tests are tagged `@@ tag("integration")`.

- `sbt test` — all tests (~6s, requires network)
- `sbt "testOnly -- -ignore-tags integration"` — unit and offline HTTP integration tests (~1s, offline)
- `sbt "testOnly -- -tags integration"` — live-network integration tests only

`BatchModeSpec` exercises the CLI-to-filesystem/HTTP pipeline with scoped temporary roots and `TestClient.layer`, including both vendors' galleries, seven/single/placeholder cases, binary downloads, format-dependent filenames, continued failures, staging cleanup and retries, without reaching vendor sites. It also verifies that single-URL mode doesn't download images. `ScraperIntegrationSpec` separates fixed HTML served by `TestClient.layer` from live vendor checks. Exact missing-metadata, single-image and placeholder assertions use fixed fixtures (including the historical Esence 2014 example), not mutable product pages. Live checks use available Mei Leaf pages and Meetea's 8582 Menghai TF 1998 page. The Meetea smoke check requires unique full-size gallery URLs without fixing the number of photos; exact gallery counts/order remain covered by deterministic parser tests. Only the live suite carries the `integration` tag and `withLiveClock`. Product removals or new photos should trigger a live-fixture refresh, not changes to parser behavior or removal of deterministic edge-case coverage.

Tests mirror the `modes/` and `parse/` packages, including vendor parser specs under `parse/vendors/`. `IndexParserSpec` covers title/URL extraction, missing titles, category filtering, canonicalization, pagination, and URL-based deduplication despite different titles. `IndexModeSpec` runs CLI-to-HTTP-to-filesystem scenarios with temporary working directories, including named console records, first/repeated/addition/disappearance/reappearance runs, multi-page deduplication, unchanged plain-URL history, failed later pages, corrupt/unreadable state, and lock refusal/retry. Its separate tagged live smoke test fetches Meetea's current news page.

`GmailSpec` uses a scoped, non-forwarding GreenMail server on an ephemeral loopback port to exercise exact email subjects, HTML body/link text and URLs, Unicode and HTML escaping, private multi-recipient delivery, authenticated STARTTLS, wrong credentials, untrusted certificates, and refusal to downgrade to plaintext. A bounded scripted loopback SMTP server isolates rejection of a second submission after accepting the first; plaintext is enabled only for that test seam, never production. Config tests use a scoped ZIO config provider, never the developer's real credentials. Index notification tests verify titles reaching the sender, all-recipient success before a shared checkpoint, immediate abort, partial successful progress, and retrying only still-unseen teas on a later invocation. No test sends real Gmail messages.

Index-mode integration tests verify email-before-print-before-checkpoint order, disabled notifications, no console record or checkpoint on mail failure, side-effect-free discovery, per-tea progress and output before checkpoint failures. Keep discovery independent of processing and checkpoint implementation.

Windows deployment tests use the assembled JAR, dummy encrypted credentials, and mocked task registration. They verify hourly scheduling, independent state/logs, failure exit propagation, and rejection of plaintext credential configuration. From Windows PowerShell 5.1 in `tools/scraper`:

```powershell
$env:TEA_SCRAPER_TEST_JAR = (Resolve-Path '.\target\scala-3.8.3\tea-scraper.jar').Path
Invoke-Pester -Script '.\deploy\windows\Deployment.Tests.ps1'
```

A package-private `scrapeBatch` overload accepts the staging-cleanup effect for deterministic delete-failure tests, avoiding platform-specific permissions or file-lock races. The normal entry point always uses Java NIO cleanup.

The package-private `removeStaging` overload accepts a per-path deletion effect to test best-effort cleanup after an individual image deletion fails. Production cleanup always uses Java NIO.

Serve raw HTML fixtures with `Response(body = Body.fromString(html))`. `Response.html(htmlString)` renders template text and escapes the markup instead of serving it verbatim.

## Formatting

scalafmt (via `sbt-scalafmt`) is the canonical formatter. Config lives at `.scalafmt.conf`.

- `sbt scalafmtAll scalafmtSbt` — format all sources (incl. `build.sbt`)
- `sbt scalafmtCheckAll` — verify formatting without modifying files (use in CI)

Format on save in IntelliJ/Metals also reads `.scalafmt.conf`.

## Conventions

- **Declarative CLI parsing via ZIO CLI, encapsulated in `Cli.scala`**: define options with `Options`, arguments with `Args`, and compose them in a private `Command`; don't grow a handwritten argument-parsing loop or reorder arguments for compatibility. The top-level `parseArgs` passes arguments directly to ZIO CLI with a case-sensitive `CliConfig`, rejects leftovers, and translates library directives/errors into `CliResult`/`ArgError`. Usage is generated and formatted from that same command definition inside the parsing module, then carried as plain text in help results and argument errors. Parsing never prints or exits. `Main` only prints returned text or continues with parsed parameters; no `CommandDirective`, `HelpDoc`, or other ZIO CLI type crosses the module's public boundary. Use the lower-level `Command.parse` boundary rather than `CliApp` here so errors remain app-owned values and `Main.run` continues to render them to stderr.
- **Functional style fitting ZIO philosophy**: helpers like `fetch`, vendor parsers, processing functions, and mode entry points are top-level functions, not methods on traits/objects. `Main.program` owns argument parsing and mode dispatch so the full flow is exercisable from tests; `run` provides `Client.default.orDie` and renders failures via `tapError`. Preserve the failure channel so `ZIOAppDefault` exits nonzero; returning an `ExitCode.failure` value from `run` is still a successful ZIO effect and exits zero. Keep ZIO's default runtime logging rather than overriding loggers to separate stdout; logs may share stdout with `<name> <url>` index records. `Main` never sees a `Vendor`. Parser-level fakes aren't needed: document extraction and value rendering are pure, and thin vendor entry points have direct specs. Use `TestClient.layer` for offline tests of complete HTTP flows. Keep history and checkpoint implementation behind `SeenTeas`' scoped `withSeenTeas` boundary so PostgreSQL can replace the file backend without changing discovery or processing; do not introduce a speculative repository hierarchy now. Prefer ZIO idioms over OOP abstractions.
- **Pure extraction, effectful orchestration.** Synchronous extraction and validation helpers return `Either[ParseError, A]`, not `IO`; helpers already returning ordinary values, `Option`, `Map`, or `List` stay pure. Compose document extraction in `Either`, then lift it once with `ZIO.fromEither` inside each vendor entry point. Shared `parseImageUrls` traverses image attributes in document order and returns the first error; vendor-specific gallery selection, placeholder filtering and deduplication stay in the vendor parsers. Expected library conversion failures (e.g. decimal parsing) use `Try(...).toEither.left.map(...)`. HTTP, filesystem operations and CLI parsing remain effects; CLI parsing uses zio-cli and validates directory existence.
- **Parse and validate collection-index input at the boundary.** `parseIndex` in `modes/batch/BatchMode.scala` owns complete record parsing and returns `Either[IndexError, List[IndexEntry]]`, containing only `IndexEntry(id, title: Title, url: URL)` values. `parseIndexUrl` delegates to shared `parseHttpUrl` in `parse/UrlParsing.scala`; CLI index URLs and saved history use the same validation. That shared helper documents the version-pinned scheme workaround, normalizes HTTP(S) schemes and host casing, and preserves path/query casing. `scrapeBatch` lifts the result after reading the file. Normalize title whitespace and validate every record before scraping. Downstream discovery and scraping use typed values directly, never split raw index text or produce `IndexError`. Vendor support remains a mode-routing concern, not URL syntax validation.
- **Vendor + TeaType are pure tag enums** in `domain/`. Neither carries display names or hosts (`TeaType` only has its hierarchical `parent`; `Vendor` has no properties). Rendering, routing, and label parsing stay outside the enums. Adding tea-page vendor support: add `parse/vendors/<vendor>/TeaParser.scala`, a `Vendor` case, a `renderVendor` branch, and a `scrapeTea` host/parser branch in `modes/tea/TeaScraper.scala`. Adding index support is independent: add `parse/vendors/<vendor>/IndexParser.scala` returning `TeaIndexPage` and extend `modes/index/IndexScraper.scala` routing/traversal, reusing cumulative history. Adding a tea type: add the enum case, a `renderTeaType` branch, and vocabulary. Exhaustiveness checks rendering, but cannot enforce host routing or vocabulary entries.
- **Why pure tag enums:** rendering, parsing, and routing are all separate concerns and we want them to stay separable so that future ones (JSON output, more vendors, fuzzy host matching) don't have to touch `domain`. (Scala 3 enums don't support per-case method bodies anyway, so co-locating these concerns on the enum was never an option.) Don't put `displayName`, `host`, or `scrape` back on `Vendor`; don't put `displayName` back on `TeaType`. If you need a new piece of per-case data, add a new top-level function with an exhaustive match.
- **TeaType label parsing** lives in `parse/TeaTypeVocabulary.scala` (`lookupTeaType(label): Either[ParseError, TeaType]`), called directly by both pure extraction pipelines without a separate effectful wrapper. Matching is case-insensitive against a single shared `teaTypeVocabulary: Map[String, TeaType]` with lowercase keys. Whole vocabulary names may appear anywhere in the label, with Unicode-aware word boundaries preventing matches inside larger words (e.g. `"flavoured tea"` is not `"red tea"`). Labels like `"Green Tea"`, `"Zelený čaj"`, and `"Tmavý čaj (Shu Puer)"` use the same lookup; `"shu puer"`, `"shu puerh"`, and `"ripened tea"` are aliases for `ShuPuerh`. `"raw puerh"` is an alias for `ShengPuerh`, including Mei Leaf's `"Raw PuErh Tea"` breadcrumb. Accept exactly one distinct `TeaType`; repeated names and synonyms for that type are OK, but zero matches fail as unknown and multiple distinct types fail as ambiguous (including a parent and child named together). Both failures are `ParseError` values, never a first-match fallback. Don't add per-vendor label maps and don't lean on `renderTeaType`'s output for parsing.
- **One vendor/mode parser per file** under `parse/vendors/<vendor>/`: `TeaParser.scala` exposes `parseMeileafTea` or `parseMeeteaTea`, taking `(html: String, url: URL)` and returning `IO[ParseError, TeaListing]`; `IndexParser.scala` exposes `parseMeeteaIndex` returning `IO[ParseError, TeaIndexPage]`. Tea parsers set `vendor` and preserve the supplied `info.url`. URLs remain typed values; pass `url.encode` to JSoup as the base URI. Reuse shared element/attribute/image helpers for tea extraction. Multi-element selection and index category exclusions stay vendor-specific.
- **Mei Leaf image galleries**: read `data-image-src` from `div.product-info__gallery img.image-gallery__main` in document order. These elements declare the large version of every gallery image, including inactive images whose `src` is a lazy-loading placeholder. Ignore thumbnail images, the repeated active-image `src`, and unrelated page images; don't rewrite thumbnail filenames to guess larger URLs. Resolve relative URLs with `parseImageUrl` and deduplicate while retaining order. A missing gallery is an empty image list; a declared but empty or invalid image URL fails with `ParseError`.
- **Meetea image galleries**: read the full-size `href` values of `div.p-detail a.p-thumbnail` in document order. If no thumbnails exist, use `div.p-detail a.p-main-image` instead, avoiding the repeated main image in multi-image galleries. Resolve relative links against the product URL, require valid absolute HTTP(S) URLs, remove duplicates while retaining order, and exclude the known `/cms/img/common/missing_images/` placeholder paths on either the shop or CDN host. Don't use thumbnail `img.src`/`data-src`, which may be small images or lazy-loading placeholders. A missing gallery is an empty image list; a declared but empty or invalid link fails with `ParseError`.
- **Native ZIO HTTP** (`zio-http`): use `ZClient.batched` + `Request.get` + `URL.decode`. Shared `fetch` rejects non-success HTTP statuses before parsing, including maintenance responses containing otherwise valid listing markup. `HttpError` is an enum with `RequestFailed(cause)` and `UnexpectedStatus(url, status)`. Don't bridge from JDK's `HttpClient` with `fromCompletableFuture`.
- **Functional error handling — no exceptions for domain errors.** Domain errors are values returned through ZIO's error channel (or `Either`), never thrown. Compose with `ZIO.fromOption(...).orElseFail(SomeError(...))` (or `Either` + for-comprehension) instead of `throw`. Domain error types like `ParseError`, `HttpError`, `UnsupportedVendorError`, `ArgError` are plain case classes and do **not** extend `Throwable` — they're data, not exceptions. The only allowed `throw` is something the JVM/library does on its own behind a boundary we wrap (e.g. JSoup throwables caught by `ZIO.attempt(...).orDie`); we never throw our own error types. This is the general preferred style for Scala/ZIO code in this repo.
- **Vendor entry points are thin JSoup effect boundaries.** The ZIO ecosystem has no native HTML parser; JSoup is the standard JVM choice. Keep tea and index parsers as thin wrappers around `ZIO.attempt(Jsoup.parse(html, url.encode)).orDie`, so unexpected document-construction failures remain defects. All extraction underneath uses pure `Either` composition, lifted once with `ZIO.fromEither`. JSoup types stay internal to document parsing and HTML message construction, never domain models or public function signatures.
- **Per-component typed errors, narrow per function, composed via union types.** Components own their failures: `ParseError` (shared/vendor parsing), `UrlError` (shared URL validation, translated by callers), `HttpError` (Fetcher), `UnsupportedVendorError` (tea routing), `UnsupportedIndexVendorError` (index routing), `StateError` (index history), `NotificationConfigError` (mail configuration), `MailError` (SMTP delivery), `ArgError` (CLI), `ImageError` (image download), and `IndexError`/`FileError`/`BatchError` (batch). Functions return only their actual errors, never the broad `ScraperError` trait. `scrapeIndex` returns only `HttpError | ParseError | UnsupportedIndexVendorError`; `runIndexMode` composes discovery, processing and checkpoint errors. `Main.program` composes all mode errors. Batch catches per-tea errors only to print diagnostics and collect IDs before failing with `BatchError`. Translate library Throwables at boundaries: HTTP via `HttpError.RequestFailed`, mail/file operations via their component errors, and unexpected JSoup failures via `.orDie`. Our errors never extend `Throwable`; `Client.default.orDie` keeps startup failures out of application error unions.
- **Common `ScraperError` trait carries user-facing rendering.** All app error case classes/enums extend `ScraperError` (in `scraper/ScraperError.scala`) and implement `def message: String` — each error knows how to render itself for the user. `Main.run` doesn't pattern-match the union; it just calls `err.message` and prints it via `Console.printLineError`. Defects (anything outside the error channel) crash the app as ZIO defaults — that's the desired behavior. The trait is for *rendering only*, not for replacing narrow per-function error types: functions still return their specific error (e.g. `Either[ParseError, String]` or `IO[ParseError, TeaListing]`), never a broadly typed `ScraperError` result. When you add a new error type, extending `ScraperError` is what the compiler enforces (abstract `message` must be implemented) — and union-typed call sites automatically pick up the new member without a pattern-match update. Note: for `ParseError(message: String)` the case-class field accessor auto-implements the trait; for errors with derived messages (`ArgError`, `HttpError`, `UnsupportedVendorError`), provide an explicit `def message: String`. `ArgError` combines its diagnostic with the parsing module's already-formatted usage.
- **Optional fields**: `TeaInfo.cultivar` is `Option[String]`; `origin` is `Option[Location]`; `season` is `Option[Season]`; `elevation` is `Option[Elevation]`; `pricePerGram` is `Option[PricePerGram]`. Different vendors surface different fields (e.g. meetea has no elevation). Text skips absent optional metadata; JSON emits `"N/A"` strings because the webapp's tea JSON loader requires those fields. Price is an exception: both formats retain `price: N/A` when it is absent. Both formats render `Elevation` as `"{n}m"`, `Location` as comma-separated parts in **most-specific-first order** (reversed from the internal least-specific-first storage, so output matches the original page wire format), and `Season` via `renderSeason`. Other fields are required; `description` (a `Description`) and `brewingInstructions` may be the literal string `"N/A"` (wrapped in `Description` where the type demands it) until parsing is implemented.
- **Per-gram prices**: `PricePerGram` stores exact `BigDecimal` CZK/g, never a package total, floating-point value, formatted string, or `"N/A"`. Its `fromCzk(amountPerGram)` constructor returns `None` for negative values; absence belongs in `TeaInfo.pricePerGram`. Rendering alone applies one-decimal `HALF_UP` rounding and keeps the existing `price` output key (e.g. `26.821596` becomes `"26.8"`, and `10` becomes `"10.0"`).
- **Meetea package pricing**: find the option labelled `50 g ...` in the `Balení` selector, then combine the selector's `data-parameter-id` and the option's `value` to locate the matching `.price-final .price-final-holder` class (e.g. `17-32`). Those IDs are not gram weights. Hidden price spans are present in the raw HTML, so no browser interaction or JavaScript execution is needed. Parse the matching CZK amount with decimal arithmetic and divide by 50. No 50 g option means `None`; missing identifiers, missing/malformed/negative prices, other currencies, or ambiguous 50 g options fail explicitly. Do not substitute another package or use the default/from-price.
- **Meetea label collection**: `parseLabels` keeps only existing labels with nonempty extracted text, uniformly for all label names. It does not know which labels are required or optional; consumers decide how to handle missing labels. Keep `cultivar` as the optional lookup of `"Odrůda"` so missing/empty values remain `None` and render as `"N/A"` in JSON.
- **Meetea descriptions**: the first paragraph of `div.p-short-description` is the tea name. Join the following description paragraphs in document order, stopping at a separator/non-paragraph element or a metadata paragraph (a `strong` label ending in `:`). Extract each whole paragraph, including inline formatting, rather than only its first `span`. Collapse all whitespace, including line breaks, tabs and nonbreaking spaces, to single spaces and trim the result. Missing/empty descriptions fail explicitly.
- **Meetea tea-type labels**: accept `"Druh podle zpracování"` or the shorter `"Druh"`, with the full nonempty label taking precedence. Missing/empty primary values fall back to the shorter label; if neither has a nonempty value, fail explicitly. Unknown/ambiguous nonempty values fail rather than falling back. Both use the shared vocabulary, including `"Sheng Puer"`/`"Sheng Puerh"` and `"Shu Puer"`/`"Shu Puerh"` aliases.
- **Meetea harvest labels**: parse either `"Sklizeň"` or `"Doba sklizně"` with the shared `parseSeason`; a nonempty `"Sklizeň"` takes precedence. Missing/empty primary values fall back to `"Doba sklizně"`. If neither has a nonempty value, `season` stays `None`.
- **`Season` is a three-variant ADT** in `domain/Season.scala`: `Year(year: Int)` (e.g. `"2025"`), `SeasonOfYear(name: SeasonName, year: Int)` (e.g. `"Spring 2008"`), `MonthOfYear(month: Month, year: Int)` (e.g. `"March 2026"`). `SeasonName` and `Month` are both pure tag enums in `domain/` with cases spelled in their canonical English render form (`Spring`/`Summer`/`Autumn`/`Winter`, `January`/`February`/…). `renderSeason` interpolates them straight via Scala's default enum `toString` — no per-case render branch needed, so there's no `renderSeasonName`/`renderMonth`. We deliberately don't reuse `java.time.Month` because its case names are SCREAMING_CASE and don't match our render style. The domain encodes the *granularity* (year vs. season vs. month) — language-specific spellings live in `parse/SeasonParsing.scala`. Lookup is two-stage: first a case-insensitive scan of `SeasonName.values` / `Month.values` matches anything whose spelling equals an enum case name (e.g. `"Spring"`, `"march"`, `"MARCH"`), then `extraMonthVocabulary` catches spellings that don't (e.g. `"Březen"`). Vocabulary entries only exist for the second category — the English month/season names aren't duplicated. Adding another language: extend `extraMonthVocabulary` (or add an `extraSeasonNameVocabulary` if Czech-style season names show up). Adding another granularity (e.g. day-precision): add a `Season` case + a `renderSeason` branch.
- **Opaque-type wrappers in `domain/`** for fields that would otherwise be primitives: `Title`, `Name`, `Description` (over `String`), `Elevation` (over `Int`), `Location` (over `::[String]`, i.e. non-empty `List[String]`), `PricePerGram` (over `BigDecimal`), plus the structured `URL` from `zio.http` for `TeaInfo.url`. Each opaque type lives in its own file under `domain/` and has a `value` extension method returning the underlying type. Most expose an explicit `apply` constructor with no validation beyond what the type itself encodes (e.g. `Location` enforces non-emptiness via `apply(head: String, more: String*)`; a separate `Location.fromList(List): Option[Location]` lifts runtime lists). `PricePerGram` instead exposes `fromCzk` to enforce its non-negative invariant. Constructors are explicit (`Title("…")`, `Elevation(900)`, `Location("China", "Fujian", "Fuding")` — note **least-specific first**, opposite the page wire format), no implicit conversions. To add a new unvalidated wrapper, copy `domain/Title.scala`; use a checked constructor when the domain has an additional invariant. `brewingInstructions` stays as `String` while its parsing is unimplemented.
- **String → typed-value parsing lives next to its only caller, then lifts to a shared file when a second vendor needs it.** Cleaning raw HTML into a typed domain value is a parsing concern. Single-vendor helpers stay private in that vendor's file (`parseElevation` in `parse/vendors/meileaf/TeaParser.scala`). Cross-vendor helpers have shared files: `parseLocation` in `parse/LocationParsing.scala` and `parseSeason` in `parse/SeasonParsing.scala`. `parseLocation` reverses wire order on read; rendering reverses it on write, preserving canonical least-specific-first storage. Don't preemptively put parsing factories on domain opaque types.
- **Parsing helpers surface vendor weirdness rather than silently swallowing it.** Don't `.filter(_.nonEmpty)` after splitting on a separator: a blank field on the page (e.g. `"Fuding, Fujian, "`) parses to `Location("", "Fujian", "Fuding")` and renders with a visible trailing comma. The user has asked to be alerted to typos/missing-data on vendor sites, not have them disappear. `parseLocation` only returns `None` when the input is purely separators (Java's `split` returns an empty array), which is unambiguously "nothing there."
- **Integration tests need `@@ withLiveClock`** — otherwise ZIO Test's default `TestClock` warns about not advancing time during real HTTP calls.

## Gotchas

- **Do not let independent compilers share outputs concurrently.** IntelliJ's native Scala compiler and sbt (including WSL sbt on the same checkout) can both use `target/scala-*/classes`. A competing IDE build can delete or replace `.class`/`.tasty` files while sbt compiles tests, causing `error while loading`, `NoSuchFileException`, and cascading missing-symbol errors even after `clean`. Pause IDE compilation during command-line builds, or configure separate output directories.
- **`sbt clean` after renaming top-level defs or their source files.** Scala 3 compiles top-level functions into synthetic `<file>$package` classes; sbt's incremental compiler can leave stale ones behind, causing `NoClassDefFoundError: <file>$package$` at runtime. A clean rebuild fixes it.
- **Don't put code back in the unnamed (default) package.** With sbt's default `ScalaLibrary` classloader layering, test classloaders can't see `<file>$package$` synthetics for top-level defs in the unnamed package from a cold cache, throwing `NoClassDefFoundError` on every test that calls a top-level function. Keep every source under `cz.dusanrychnovsky.myteacollection.scraper` and its named subpackages, including `modes` and `parse.vendors`.
