# AGENTS.md

`ui-apps/info/` is the public site of Niord (Angular project `niord-info`): the anonymous browser for
published Navigational Warnings and Notices to Mariners, plus the publications list and the teaser
embedded on other sites. Nobody logs in, nothing is edited, every request is a read. Its readers are
at sea on a metered satellite link, so **the size of the first visit is a requirement of the product,
not a result of the build**: `ui-apps/info/bundle-baseline.json` records what that visit costs,
`npm run bundle:info` fails when the measured transfer passes it, and four budgets in `angular.json`
fail the build itself.

How the site is built and served — every rule's mechanics, the commands, the container image and its
proxy contract, the gate — is [docs/public-site.md](../../docs/public-site.md). The rules both
applications share are in the [workspace AGENTS.md](../../AGENTS.md). The live defects you will meet
before you have changed anything are in [docs/backlog.md](../../docs/backlog.md) under "The public
site": read them before reporting one.

## Decisions

- **Nothing from the administration application, ever**, and no `keycloak-js` or
  `@angular/forms/signals`: there is no identity here and no edit flow. Lint and the separation
  check hold it; the image holds the built files alone and guarantees nothing.
- **Everything a template reads is a signal, an input, or a constant fixed before the first render.**
  The site is zoneless, so a plain mutable field renders its construction-time value and never
  updates. No `setTimeout` debounce; work after a render uses `afterNextRender` / `afterRenderEffect`.
- **A failed read, an empty read and a read on its way are three different things on screen**,
  because "no warnings in this area" and "the list did not load" are not the same sentence to a
  mariner. Every surface that reads says which, in a live region that is there before the words are,
  and a read that fails empties what it replaces.
- **The time zone is the deployment's** (`info.config.ts`), because an anonymous site has no domain
  to take one from. Month and weekday words come from the language's own bundle keys, never from
  `Intl`'s locale data: browsers ship reduced data and fall back to English without an error. There
  is no date library and no inline lint disable.
- **Message HTML reaches the page only through the shared sanitiser** (the `safeMessageHtml` pipe),
  and wears `.message-details-html` wherever it is bound. Markup is never built as a string: a badge
  or a label is a component with real elements.
- **How a message looks is not this site's to decide.** The marks come from `@niord/map/map-styles`,
  the portrayal the administration app draws; a layer here never builds a `Style` of its own.
- **Dialogs open lazily, through `openInfoDialog`.** A static `inject(Dialog)` in an eagerly loaded
  file puts the overlay, the portal and the focus trap into every first visit.
- **The menu bar wears the administration header's colours, not its layout** (the owner,
  2026-11-02): centred items, no logo, the four views as a row of icons on a phone rather than a
  burger, each language as its own button rather than a dropdown.
- **The menu bar and the filter bar are sticky, never fixed, and have no fixed height**: they wrap in
  a long language. What is sized or scrolled against them reads `--niord-pinned-bars-height`.
- **Country colours are tokens, never classes.** A new rule in `src/styles/` is only for what neither
  a shared class nor a utility can express.
- **No new user-visible text.** The existing keys stay as they are, spelling included: the current
  site's wording is the contract with its readers. A new key is for something that has no text today
  (a screen-reader label most often), and carries English only. An authority's own words come from
  its branding files, never from a key of the bundles.
- **Text from the backend says which language it is in**: the element that renders it binds
  `[appContentLang]` to the language the text came in.
- **One service owns browser storage** (`core/services/preferences.service.ts`). A country's cookie
  statement names every stored key, so a new key is added to `core/services/preference-keys.json` and
  recorded in `country-kit/API-CHANGES.md`.
- **Every call is relative, on the site's own origin.** No base URL, no interceptor rewriting one.
- **Printing is the backend's PDF**, composed in `features/messages/message-pdf-url.ts`. That
  endpoint reads the administration search names (`area`, not the public API's `areaId`) and reads an
  absent series as unrestricted, so the list address names the series of the rows on screen and is
  offered only once the read for the current filter has settled with a non-empty series set.
- **A failed settings request never shows a test badge.** The deployment ribbon and the test-data
  watermark show only on the backend's word; no answer leaves the build's mode,
  `production` in the base product, so neither shows. The watermark's words
  are the backend's fixed English label, the one stated exception to the keyed-string rule.
- **The container serves the site and nothing else.** It passes only GET and HEAD, only the paths
  the site itself calls, and the two report paths are named one by one, because the rest of that
  family is an administration surface. No page
  carries an inline script: the policy forbids it, so what has to run before the router starts goes
  at the top of `main.ts`, where it must not be able to throw.

## Traps

- **A first visit lands on `/messages/details`**, the route `bundle-baseline.json` names and
  `bundle:info` measures. A change to that redirect changes `landingRoute` and `landingEntryPoints`
  in the same commit.
- An improvement `bundle:info` reports is never accepted on its own: `--update-baseline` is a
  deliberate act.
- `npm run verify:info` is most of the Info gate, not all of it: the gate also runs `docs:check` and
  `test:guards`. `npm run layout:info` and `npm run test:container:info` are run by hand on the base
  build when a change can reach them; the layout is only visible in a browser, so `layout:info` is
  the one check that sees a moved bar, a reshaped card or a label a translation grew.
- A parameter a print address gains is added to the two query maps at the top of
  `nginx/default.conf.template` in the same change, or the container answers 403.
- In nginx, a location that sets a header of its own drops the server's `add_header` lines, so every
  such location includes the headers file it needs again: the security headers, or the common ones
  under a sandbox policy.
- Every tile address names `https:` itself: the policy takes images over https only, and the
  container serves plain HTTP behind a TLS front.
- The two build configurations, `production` and `local`, are each standalone. Angular merges
  composed configurations shallowly, so a comma-composed `production,<other>` silently drops
  production's own keys.
- The Tailwind scan excludes spec files on purpose: a spec quoting a class name out of a message's
  HTML would emit a utility of that name into the shipped stylesheet.
- A glyph with no entry in `shared/icons/info-icons.ts` renders nothing.
- [docs/definition-of-done.md](../../docs/definition-of-done.md) is written for the administration
  app. Where it and this file differ — Signal Forms, new visible text, the domain's time zone, the
  shared wrappers — this file is the rule here.
