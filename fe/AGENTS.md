# AGENTS.md

`fe/` is the Angular workspace of Niord. It holds two applications that ship separately and share one
`package.json`, one lockfile and one set of tool configurations:

| Folder           | Angular project | What                                                                                                     |
| ---------------- | --------------- | -------------------------------------------------------------------------------------------------------- |
| `ui-apps/admin/` | `niord-app`     | the administration app — message editor, firing-area schedule, admin and sysadmin areas, behind Keycloak |
| `ui-apps/info/`  | `niord-info`    | the public site — anonymous message browser, map, print views and publications, no login                 |

Everything beside `ui-apps/` — `styles/`, `shared-map/`, `shared-html/`, `languages/`, `docs/`,
`scripts/` — belongs to both applications or to the workspace. `languages/` holds the base product's
one language pack, `en`; every other language is a pack in a country repository. `.niord/` is
generated. The kit a country builds its frontend with, `country-kit/`, sits beside `fe/` at the
repository root ([country-kit/README.md](../country-kit/README.md)).

Each application has its own `AGENTS.md`: [ui-apps/admin/AGENTS.md](ui-apps/admin/AGENTS.md) and
[ui-apps/info/AGENTS.md](ui-apps/info/AGENTS.md). **Read the public site's file before touching it**:
the size of its first visit is a product requirement with a checked-in baseline. Repository-wide
rules, and what an `AGENTS.md` holds, are in the [root AGENTS.md](../AGENTS.md). The documentation set
is [docs/](docs/), and the administration file names the order to read it in; the commands are in
[README.md](README.md).

## Decisions (both applications)

- **Zoneless and signal-first, as a rule.** No `zone.js`, no `NgZone`, no `ChangeDetectionStrategy`
  annotation; an `effect()` only moves state out of the signal graph.
- **No component library.** Behaviour is composed from `@angular/cdk` and `@angular/aria` and wrapped
  once per application; never add a component library (no PrimeNG, no Material, no paid packs).
- **Every user-visible string is a Transloco key.** A text that names an authority (the footer, a logo,
  a legal document) is branding, in a country's overlay, never a key of the base bundles.
- **The time zone comes from the data, never the browser.** A missing zone disables, it never guesses.
- **No server data is held beyond the view that shows it.** No client-side cache; component lifetime
  is data lifetime. Sibling views of one list share a read by taking the service from the `providers`
  of the component that hosts their outlet, not from a route's: a route's `providers` outlive the
  component the route activated and hand the returning reader the data they left. Fix over-fetching
  structurally, never by holding.
- **The base product is country-unaware.** A country's differences live in its own repository, at
  the seams `country-kit/seams.json` catalogues; this tree holds no country's folder, configuration,
  tokens, assets or pack, and shared code never branches on a country. A country's files reach base
  code only through `@niord/admin/api` or `@niord/info/api`. A hook, a slot or an export of
  `public-api.ts` is a contract kept across versions: added deliberately, recorded in
  `country-kit/API-CHANGES.md`, removed only after it has been deprecated for at least one base
  product version both countries have taken. A security fix to a file under `ui-apps/<app>/src/app/`
  adds `{ version, files, summary }` to `country-kit/security.json` in the same pull request, so a
  country's override of that file fails set-up until the fix is merged into it. The contract is
  [country-kit/README.md](../country-kit/README.md) and
  [docs/country-deployments.md](docs/country-deployments.md).
- **No function copies repository content into the database.** A deployment's texts, settings,
  templates, scripts and reports belong to its operators: neither application offers a reload from
  the server's files or a reset to default
  ([code-data-config-plan.md](../docs/code-data-config-plan.md)).
- **A map change is made in `shared-map/` and measured for both applications**; how a message is
  drawn comes from the one portrayal definition there, which the backend's map images read too.
- **What the HTML a message carries may render is decided in `shared-html/`.** It is the one place
  that may mark message HTML safe.
- **Comments are self-contained**: no tracking ids, phase labels, dates or pointers at documents.
- **Format only the files you changed** (`npx prettier --write <paths>`); never `npm run format`.

## Traps

- **Every `ng` command names its project** — `ng build niord-app`, `ng test niord-info`. A bare
  `ng build` or `ng serve` stops with "Cannot determine project"; a bare `ng test` or `ng lint` does
  not choose and does not fail: it runs both projects' targets one after the other.
- The npm scripts stage the language packs into `.niord/build/<app>/` before they call `ng`; a bare
  `ng serve` or `ng build` needs `npm run languages:stage` first.
- The e2e scenarios (`E2E_SCENARIOS=1`, `ui-apps/admin/e2e/scenarios`) **write** data: only against
  the sample deployment, by hand, never in CI. The accessibility run (`E2E_A11Y=1`) is read-only and
  has the same limits.
- A check that passes because its pattern stopped matching fails nothing by itself, so run the guard
  that owns what you changed:
  - `npm run paths:check` after an edit to `angular.json`; `npm run contents:check` after an edit to
    an `assets` entry, an asset overlay, a `language.config.ts` or a pack. A stray path or file
    builds green and ships.
  - `npm run languages:check` after an edit to an `en` bundle or `languages/en/renames.json`. A key a
    country's pack lacks fails that country's build at its bump, so a new or renamed key is named in
    the pull request.
  - `npm run test:guards` after an edit to `eslint.config.js`, a guard script, a folder the lint
    boundaries name, an HTTP call or a role-gated item (it holds them to the backend's endpoint
    table), the public site's routes, its print addresses or its nginx query maps.
  - `npm run docs:check` after a change to README.md, an `AGENTS.md`, `docs/` or the kit's documents.
  - `node ../country-kit/example/run.mjs --work <dir>` (or `verify-local`) after a change to the kit,
    its example, the zip's include list or a root file of the workspace: a country builds from what
    the zip carries, and a file the zip leaves out builds green here and fails there.
  - `npm run build:info && npm run bundle:info` after anything that can reach the public site's
    first visit.
- A country word in a file under `fe/` or `country-kit/` fails `test:guards`. Remove the word or
  allow it in that file with a reason (`country-kit/country-words.json`); a document never names a
  word to explain one — it points to the list.

## Framework idioms and review

The vendored [`.claude/skills/angular-developer/`](.claude/skills/angular-developer/SKILL.md) skill
(update by copying, never by editing; see its `VENDORED.md`) owns generic Angular APIs, with the
`angular-cli` MCP where a session has it; the `docs/` set owns everything specific to these
applications and wins where the two meet.

A change is reviewed against [docs/definition-of-done.md](docs/definition-of-done.md), which names
the gates of each application and where each rule is written.
