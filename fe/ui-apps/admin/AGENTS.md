# AGENTS.md

`ui-apps/admin/` is the administration application of Niord (Angular project `niord-app`): the message
editor, the firing-area schedule, and the admin and sysadmin areas, against the Niord REST API with
Keycloak authentication. The rules both applications share are in the
[workspace AGENTS.md](../../AGENTS.md).

## Decisions

- **Do not invent a second way.** Before building a layout, a navigation step, a control or an icon
  for an action, find where the app already does that job and do it the same way. An actions menu is
  the cog trigger with its chevron, everywhere. See the Foundation rules in
  [docs/ui-standards.md](../../docs/ui-standards.md).
- **An editor sees what a mariner will see.** Message content renders through the shared
  `MessageHtmlSanitizer`, and the rich-text editor holds the same declarations and class vocabulary.
  Never call `bypassSecurityTrustHtml` in a component; `<app-sandboxed-html>` is the separate,
  sandboxed answer for a whole backend-generated document.
- **Every user-visible string is a Transloco key in `languages/en/i18n/admin/en.json` only.** No
  language but English is written in a base product pull request: every other language is a
  country's pack, translated in its repository
  ([fe-country-split-plan.md](../../../docs/fe-country-split-plan.md) §4.5, §4.6). A renamed key is
  named in `languages/en/renames.json` and as a rename in the pull request, so each pack migrates.
  There is no fallback language: a key missing at runtime renders as the key.
- **The time zone is the domain's.** Use the zoned-date helpers and `LocaleFormatService`.
- **Data loading is a three-way rule.** `httpResource` for reactive GETs behind `hasValue()`,
  `HttpClient` for imperative GETs and every write, `rxResource` only when an operator must live
  inside the resource.
- **Signal Forms** (`@angular/forms/signals`) for every edit flow; every schema rule is bound with
  `[formField]`.

## Reading order (`../../docs/`)

1. [architecture.md](../../docs/architecture.md) — layers, import boundaries, data flow, state, extension points, admin shell, map layer
2. [platform.md](../../docs/platform.md) — bootstrap, configuration overlay, auth, domains, i18n loading, deployment
3. [angular-conventions.md](../../docs/angular-conventions.md) — signals, effects, data loading, Signal Forms, templates, routing, Transloco
4. [typescript-conventions.md](../../docs/typescript-conventions.md) — compiler flags, lint, naming, closed sets, wire vs model
5. [coding-standards.md](../../docs/coding-standards.md) — error handling, dates and time zones, comments, commit gates
6. [ui-standards.md](../../docs/ui-standards.md) — component catalogue, overlay surfaces, forms, accessibility
7. [styling-reference.md](../../docs/styling-reference.md) — every token and Layer-3 class
8. [testing.md](../../docs/testing.md) — unit harness, spec idioms, e2e fixtures
9. [definition-of-done.md](../../docs/definition-of-done.md) — the bar a change has to clear, and how a change is reviewed
10. [country-deployments.md](../../docs/country-deployments.md) — the base product's seams and defaults, the token contract, where a difference lives
11. [backend-api-notes.md](../../docs/backend-api-notes.md) — wire contracts that are not obvious
12. [features/](../../docs/features/) — one document per area; [publications/](../../docs/publications/) — the publications domain
13. [backlog.md](../../docs/backlog.md) — before go-live, maintenance, deliberately not built

## Publications

Read [docs/publications/domain-rules.md](../../docs/publications/domain-rules.md) before touching
anything under `features/admin/sections/admin/publications/`. The specifications
([DATA-MODEL.md](../../docs/publications/DATA-MODEL.md), [API-CONTRACT.md](../../docs/publications/API-CONTRACT.md))
are guarded by `node scripts/publications/spec-check.js`.
