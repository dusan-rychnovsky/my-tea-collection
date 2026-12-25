# My Tea Collection

- [webapp/](../webapp/): Spring/Java application; [webapp guidance](instructions/webapp.instructions.md).
- [tools/scraper/](../tools/scraper/): Scala/ZIO scraper; [scraper guidance](instructions/scraper.instructions.md).
- [teas/](../teas/): collection data. Each app has its own toolchain.

## Git and files

- Use short imperative commit messages describing what changed, not the tool used. Never add tool
  attribution or co-authored-by trailers.
- Never commit without explicit approval: show the diff/summary and ask first.
- Structural/repository-wide moves commit directly to `main`.
- Always write LF, never CRLF; verify new files on Windows. Root `.gitattributes` enforces LF;
  local `core.autocrlf` must remain `false`.

## Collaboration

- Challenge questionable naming, design, or non-idiomatic requests before implementing: explain
  the concern, propose alternatives, and confirm whether to proceed as requested.
- Follow each stack's idioms: Spring/Java in the webapp, Scala/ZIO in the scraper.
- Cover changes with tests at the appropriate level. Run the affected app's full test suite after
  changes; do not run the other app's suite.
- After a change is complete and green, obtain an independent sub-agent review. Check introduced
  bugs, security, unit/integration coverage of changed paths, naming, style, design, and stack
  idioms. Surface and address findings before considering the change done.

## Maintaining instructions

- Add durable decisions, constraints, workflows, intentional naming, non-obvious pitfalls, and
  exact validation commands. Keep only a short purpose/architecture map for navigation.
- Do not duplicate dependency versions, class/field inventories, implementation mechanics,
  CLI/reference documentation, exhaustive test summaries, test counts, or dated baselines.
  Link to manifests, source, tests, and operational runbooks instead.
- After changes, update instructions when a documented decision, convention, or workflow changes,
  not merely because a feature was added. Shared guidance belongs here; app-specific guidance
  belongs in its scoped `.github/instructions/*.instructions.md` file.
