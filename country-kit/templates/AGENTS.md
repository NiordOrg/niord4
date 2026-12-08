# AGENTS.md

This repository is a country of Niord: its backend module in `be/`, its frontend in `fe/` and its
pipelines in `.github/`. It builds on one version of the base product, the country-unaware Niord,
which it never copies or edits. Below, `<cc>` is the country code in `fe/niord-country.json`, and
`<version>` is `be/pom.xml`'s `<parent>` version, the base product version it builds on.

`init` wrote this file from the kit's agent template. It names no country: keep the country's own
rules in a section of their own below it. `CLAUDE.md` beside it imports this file with the line
`@AGENTS.md`, which loads it in Claude Code (a country that kept its own `CLAUDE.md` adds that line
to it): keep every rule here.

This file holds what the kit's documents and the code do not tell you before you act: the rules
that bind every change, and the traps. Everything else is in the documents below; where this file
and they differ, they are right, and this file is brought up to date.

## Read first

`node setup.mjs` in `fe/` unpacks the kit of `<version>` into `.niord/kit/` at the repository root,
and the base product's frontend into `fe/.niord/base/`. Read the kit's documents in `.niord/kit/`,
since they match the version you build against:

- `.niord/kit/docs/README.md`: the guides, and who reads which. The standard path of a new country
  is in `.niord/kit/docs/country-guide.md`, the reference behind it in
  `.niord/kit/docs/country-guide-in-depth.md`, the set-up an AI agent does from an empty folder in
  `.niord/kit/docs/set-up-prompt.md`, and what an operator sets up in a running system in
  `.niord/kit/docs/operators-guide.md`.
- `.niord/kit/README.md`: the kit's reference: every frontend command, every check and what to do
  when one fails. The layout of a country repository and the backend's Maven commands are in
  `.niord/kit/docs/country-guide-in-depth.md`.
- `.niord/kit/docs/responsibilities-and-upgrades.md`: what a country owns, how a base bump works
  ("How an upgrade works today") and what to do for each reason set-up, the build or the bump stops
  ("When it is red").
- `.niord/kit/API-CHANGES.md`: what each base version changed, and what a country must do.
- `.niord/kit/docs/country-api.md`: the backend contract. Read it before you write the backend or
  its bootstrap. Read it with the base product's settings file and its settings catalog, in
  `.niord/kit/backend/defaults/base/`, and with the English of its backend texts, which you fetch
  into `.local-run/<version>/read/` as "The base product's backend files" in
  `.niord/kit/docs/country-guide-in-depth.md` says.

## Traps

- Set-up and Maven need `JAVA_HOME` naming a JDK 25, exported in the shell: set-up fetches the base
  product through `../be/mvnw`.
- Run `node setup.mjs` again after any change to the manifest, a pack, branding, a seam, an
  override, a text override or the country's packages, and before any Maven build.
- `fe/setup.mjs` and `start-local.sh` are committed copies of the kit's, and `.niord/`, `fe/.niord/`
  and the workspace files `fe/.gitignore` lists are generated: none is changed by hand, and the
  generated ones are never committed.
- A backend run whose integration tests skipped reports `Tests run: 0` with BUILD SUCCESS. After a
  whole `./mvnw verify`, check that the country build group ran: in `be/target/`,
  `failsafe-reports/failsafe-summary-niord-country-build.xml` has `completed` above 0 and `skipped`
  below `completed`, and `surefire-reports/` holds a `CountryContractGuardTest` report.
- A test class runs only when it is named `*Test` (Surefire) or `*ITTest` (Failsafe).
- The plain run of `./start-local.sh` bootstraps the country's database once: start it the first
  time only when `be/bootstrap/` holds `batch-set.json` and a `domains.json` with an active domain.
- The JVM runs in UTC and nothing depends on its zone: the launcher passes `-Duser.timezone=UTC`;
  pass it on any other start too.
- On Windows, git records a new file without its exec bit: give `start-local.sh`, `be/mvnw` and
  every script `git update-index --chmod=+x <file>` after `git add` and before their first commit.

## Never

- Edit a generated file, anything under `.niord/` or `fe/.niord/`, `fe/setup.mjs` or
  `start-local.sh`. When the upgrade report says so, copy `.niord/kit/templates/setup.mjs` over
  `fe/setup.mjs`; at every bump, copy `.niord/kit/templates/start-local.sh` over `start-local.sh`.
- Add an npm dependency anywhere but `fe/country/package.json`.
- Fetch a font, or link any `https:` font face or stylesheet: fonts are files in `fe/styles/`.
- Copy base product text into a pack. The country's own wording of a base key is a text override or
  branding.
- Weaken a check, add an allow-list or escape-hatch entry, or move an address to make a build green,
  without the maintainer's say-so.
- Accept a translation or record a fingerprint on a person's behalf: `pack.mjs accept` is a person's
  act. Draft a value only when asked, and list it in the pack's `status/unaccepted.json`.
- Write a country word into a base product file, or change one from here: a base product change is
  a request to the base product, and a suspected base product bug is reported there, never patched
  here.
- Commit a secret: frontend files ship to every browser, and the settings file holds none.
- Post a bootstrap or an import to any deployment but your local one.
- Drop a database: the launcher refuses one without its mark, and a database is dropped only when a
  person says so.

## The base bump

One pull request moves `be/pom.xml`'s `<parent>` and the base and kit pins of
`fe/niord-pins.lock.json` together, on a `base-bump/<version>` branch that the Niord base bump app
or a person opens. The Base bump workflow pins, runs set-up, commits and posts one comment with
`## Human actions` as boxes and the upgrade report. The steps are "How an upgrade works today" in
`.niord/kit/docs/responsibilities-and-upgrades.md`. What binds you on it:

- Each `sha256` is the one on its line in the base product release notes, never one computed from a
  download.
- Do each `## Human actions` item in full before its box is ticked. A box is never deleted and
  never ticked for work not done. Set-up checks none of the "What a country must do" actions of
  `.niord/kit/API-CHANGES.md`, so a green set-up does not mean they are done.
- A bump that changed `.niord/kit/templates/AGENTS.md` asks for its merge into this file: carry the
  changes in and keep the country's own sections.
- A workflow file (`pack.yml`, `base-bump.yml`, `image.yml`) is copied or merged by hand: the
  workflow's token cannot push one.
- You never merge a bump. A person reviews and merges it, or the workflow does where the repository
  set `NIORD_BUMP_AUTO_MERGE` to `true` and the bump meets every condition of "A bump that merges
  itself" in the same document. While the upgrade contract is paused ("Paused until production" in
  `.niord/kit/README.md`), a bump is merged when its CI is green and the boxes are information.
- When you changed files on the bump, run `npm ci`, the build, the tests, lint, and `./mvnw verify`
  with the group count above.

## The backend

The base product's rules, which the country's backend keeps too. The contract with its reasons is
`.niord/kit/docs/country-api.md`; the start-up guard refuses most breaches of it.

- A service (`@Service`) or a controller takes its dependencies as `private final` fields set by its
  constructor, a controller's package-private. Never `@Autowired` in main code.
- Spring's `@Transactional`, reached through another bean, never by self-invocation.
- Start-up work on the database: `@EventListener(ApplicationReadyEvent.class)` with
  `@Transactional`, never `@PostConstruct`.
- Every handler is under `/rest/` and has `@PermitAll`, `@RolesAllowed` or `@DenyAll`, on the method
  or its class.
- No CORS anywhere, no protected bean replaced or added, no `JwtDecoder`, no servlet filter, no
  `@PropertySource`, no `spring.security.*` key but
  `spring.security.oauth2.resourceserver.jwt.issuer-uri`, no `management.*` key that widens the
  actuator. The contract lists the protected beans.
- Errors: throw `NiordWebException`. JSON: Jackson 3 (`tools.jackson.*`).
- A domain's time zone formats the administration app's and the backend's times; the public site's
  is `timeZone` in `fe/info/app/info.config.ts`, UTC unless set.
- A repository change never changes or deletes a deployment's rows. Templates, scripts and reports
  are data: they arrive only by the bootstrap of a fresh database (`be/bootstrap/`) or a sysadmin's
  import of a release folder, `be/bootstrap/releases/<yyyy-mm-dd>-<topic>/` with its `README.md`,
  never changed once merged. None is ever in `src/main/resources`.
- Country texts: `src/main/resources/defaults/country/texts/<lang>/`, its own keys prefixed `<cc>.`,
  and its own wording of a base key that a template or Java reads.
- The settings file, `src/main/resources/defaults/country/settings.json`, sets every key of the base
  product's or lists it in `useBaseDefault` with a reason; it sets `country`, `organisation` and
  `"niord.home": "${NIORD_HOME}"`, and holds no secret. Own settings are declared in code (an
  `@Setting` field or a static `Setting` constant) with their scope.
- The only override is a static image under `META-INF/resources/img/`, listed in `be/overrides.json`.
