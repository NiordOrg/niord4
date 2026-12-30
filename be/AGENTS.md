# AGENTS.md — backend

The Spring Boot backend of Niord, a two-module Maven reactor: `niord/` (the country-neutral base
library with the shared test harness and the suite) and `niord-app/` (the generic English deployable).
A country's deployable is a repository of its own that builds on the published `niord-parent` and
`niord-base` of a pinned version ([docs/cicd/design.md](docs/cicd/design.md) §2.1). Repository-wide
rules, and what an `AGENTS.md` holds, are in the [root AGENTS.md](../AGENTS.md).

Spring is permanent: Spring-specific code and Spring-specific tests are correct, not a compromise
left from a port.

## Decisions the code does not explain

- **Security is method security alone.** `SecurityConfig` permits every request on purpose:
  `@RolesAllowed` / `@PermitAll` (no `ROLE_` prefix) on the handler is the entire guard, and a handler
  without one fails a test and the start.
- **CORS** is `PublicApiCorsConfig` and nothing else (root AGENTS.md). Never declare a
  `CorsConfigurationSource` or `CorsFilter` bean: it would reach every path.
- **Injection:** a new service or controller takes its dependencies as `private final` fields set by its
  constructor (a controller's is package-private). The services that inject fields with
  `jakarta.inject.Inject` stay as they are; never `@Autowired` in main code.
- **Transactions:** Spring's `@Transactional`; a boundary is crossed through a dedicated bean, never by
  self-invocation, and there is no default transaction timeout.
- **Start-up work that touches the database** is `@EventListener(ApplicationReadyEvent.class)` +
  `@Transactional`, never `@PostConstruct`; pin `@Order` when the listener writes rows others read.
- **Native SQL** quotes its identifiers, which are mixed-case (`public."PublicationSeries"`).
- **Jackson 3** (`tools.jackson.*`) everywhere; Jackson 2 databind is on the classpath only for
  RESTEasy/SECOM and the criteria canonical-bytes trio — do not reach for it elsewhere.
- **Errors** are a thrown `NiordWebException`; a `null` body answers 204.
- **Mails and PDFs print values unescaped**, so a message reaches one only through `MessageHtmlCleaner`
  (`FmTemplateBuilder` cleans the messages of a report itself; a mail's caller goes through `MailHtml`),
  and any other value users type is escaped.
- **Time:** the domain's time zone formats; nothing may depend on the JVM default zone.
- **Files are rows.** Nothing writes a durable file to disk: a new file of the application is a row
  (`RepoFile`, through `RepoStore`), and the volume (`niord.home`) is a cache, made again on a miss
  and backed up by nothing.
- **Static files** under `META-INF/resources/` are only what the server's own output links to; the
  frontends are in `../fe/`.
- **The map-image renderer** draws the `osmUrl` base map only, and never pre-fetches tiles or
  pre-builds images (the OSM tile policy): _Server-made map images_ in
  [map-portrayal.md](../fe/docs/map-portrayal.md).
- **The public API's OpenAPI document** (`niord/src/main/resources/public-api/openapi.json`) is
  written by hand; nothing generates it. A change to `/rest/public/v1` changes it and the public API
  guide together. It links the guide's terms of use and never repeats them: they name the authority
  that runs a system.

## Code, data and configuration

The rules and their reasons are [../docs/code-data-config-plan.md](../docs/code-data-config-plan.md).
What binds every change:

- What an operator can see and edit in admin or sysadmin is data: every template, script and report,
  the built-ins included. Spring properties are configuration, read at start and never written to the
  database.
- A repository change never changes or deletes a deployment's rows. It may only add inert text keys
  and setting keys a deployment never had, added when missing and never changed afterwards.
- Data reaches a deployment only by the bootstrap of a fresh database (`niord/bootstrap/`) or a
  sysadmin's import. No read writes a row, nothing is reloaded from a jar or reset to a default, and
  what an operator deleted stays deleted.
- A template or other data the code needs goes into the bootstrap, never into a start-up writer. A new
  or changed template ships in a release folder, `niord/bootstrap/releases/<yyyy-mm-dd>-<topic>/`,
  never changed once merged into main. A Java change a template depends on stays compatible with the
  templates deployments hold.
- A new Liquibase changeset changes the schema, and reshapes only the values a schema change requires:
  it never inserts content, deletes rows or changes what a value says.
- A setting is declared in code (an `@Setting` field or a static `Setting` constant), never only as a
  bare key string, and a repository settings file holds no real secret. An editable `@Setting` field
  is `volatile`, and request code reads the field, not `SettingsService`: a saved value is injected
  into the field again on every node while the server runs. After a declaration change, regenerate
  the settings catalog (the command is in the README of `niord/src/main/resources/defaults/base/`).
- niord-base holds no country data, and `CountryWordsTest` fails on a country word in it; an allowed
  hit gets an entry in its list with the reason. The one listed exception in code is
  `core/publication/series/legacy/` (the legacy publication import), until the Danish cutover.
- The sample (`niord/sample/`) and the integration suite's fixture are regenerated by their scripts,
  never edited by hand, and the sample is never in a jar or an image.
- The backend contract a country builds on is [docs/country-api.md](docs/country-api.md): a protected
  bean, property or extension point changes there together with `CountryContractGuard`.

## Build, run, test

`./run.sh`, `./reload.sh`, `./test-it`, `./dev doctor` and the exact Maven forms are in [README.md](README.md).
What the output does not tell you:

- **Integration tests run on Docker Desktop** through `~/.testcontainers.properties`. The local Kubernetes of
  `k8s/` may run on a second engine (OrbStack, for example, which `k8s/README.md` is written for): never
  repoint one at the other. `docker ps` is not a readiness check when two engines exist — `./dev doctor` is.
- The first Failsafe run on a machine must be online to fetch the JUnit provider; after that Maven works
  offline from a warm `~/.m2`.

## Changing things

- `pom.xml` changes are deliberate: say why in the change, never as a side effect.
- An entry in [docs/potential-errors.md](docs/potential-errors.md) gives the location, a description,
  why it looks wrong and what exposed it. Code that cannot be tested without a production change goes
  to [docs/untestable-code.md](docs/untestable-code.md).
- A new or changed REST handler fails the endpoint table's tests until its entry in
  `niord/src/test/resources/endpoints/` is decided, and the frontend's `npm run test:guards` reads the same
  table: _The endpoint sweep_ in [docs/test-infrastructure.md](docs/test-infrastructure.md#the-endpoint-sweep).
- **Writing tests is its own task with its own rules**: follow
  [docs/test-authoring-guide.md](docs/test-authoring-guide.md) (scope, hard rules, tiers, quality bar) and
  [docs/test-infrastructure.md](docs/test-infrastructure.md) (naming, `ITTest`, containers, seed, where
  output goes).

## Reading order (`docs/`)

1. [test-infrastructure.md](docs/test-infrastructure.md) — how the suite runs
2. [test-authoring-guide.md](docs/test-authoring-guide.md) — how tests are written here
3. [cicd/design.md](docs/cicd/design.md) — how the base product is versioned and released, and the bump;
   [country-api.md](docs/country-api.md) — the backend contract a country builds on
4. [potential-errors.md](docs/potential-errors.md), [untestable-code.md](docs/untestable-code.md) — open findings
5. [secom-design.md](docs/secom-design.md), [secom-go-live.md](docs/secom-go-live.md) — the SECOM/S-124 subsystem
6. [lucene-postgres-toggle.md](docs/lucene-postgres-toggle.md) — the message full-text backend switch
