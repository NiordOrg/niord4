# docs.niord.org map

The application links out to the user manuals hosted at `https://docs.niord.org`: the editor,
admin and sysadmin manuals, built from the repository's `guides/` folder and published from there
([the guides' README](../../guides/README.md#publishing)). Which section id opens which page and
anchor is one map in code, `ui-apps/admin/src/app/core/main-shell/help/help-urls.json`, the contract
between the application and the manuals: a guard here holds the code to the map, and the map is the
file the guides' link check reads. This file explains that contract and catalogues its keys.

The manual pages are AsciiDoc output, and a section a help link opens carries an explicit id in the
guides' source, which is the anchor. The guides' link check reads the map after every build and
fails when a value names a page the build did not produce or an id that page does not have
([the anchor rule](../../guides/README.md#the-anchor-rule-a-help-target-keeps-its-id)), so a key in
the map always opens a section of the manuals built from the same commit.

## How a screen finds its manual page

Three files do the work: `ui-apps/admin/src/app/core/main-shell/help/help-urls.json` is the map,
`help-url.service.ts` beside it resolves a section id to a URL through it (the map is exported there
as `HELP_URLS`), and `help-anchor.ts` renders the `?` link. A second renderer, the `?` in the top
navigation bar, uses the same service through
`ui-apps/admin/src/app/core/main-shell/header/services/help-menu.service.ts`.

| Surface                            | How its section is declared                                                                                                                                                                                                                                                                               |
| ---------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| A routed screen                    | `data: { help: { section: '<id>' } }` on the route. The service walks the active route tree and takes the **deepest** section, so a child overrides its parent and a child without one inherits.                                                                                                          |
| An admin or sysadmin section       | `helpSection` on the descriptor in `ui-apps/admin/src/app/features/admin/section-descriptors.ts`. `buildAdminAreaRoutes` copies it into the route data of the section route, its sub-routes and its trailing-param route, so one descriptor entry = one rail item = one card = one route = one help link. |
| A dialog or any non-routed surface | `<app-help-anchor section="<id>" />`. The explicit input wins over route data — the route underneath a modal still points at its own chapter.                                                                                                                                                             |
| The geometry editor                | Its `helpSection` input, defaulting to `position-editor`. No host overrides it, so the `?` inside the Areas and Charts geometry dialogs also lands on the editor manual's Position Editor chapter.                                                                                                        |

Resolution, in `urlForSection`:

- The id is looked up in `HELP_URLS`. **An unknown id resolves to nothing and the `?` disappears** —
  a missing entry costs a help affordance, never a broken page or an error. A section with no id at
  all (the SECOM section, below) shows no `?`.
- The path (`/editor-manual/manual.html#messages`) is put after `documentationUrl`, with the base's
  trailing slashes trimmed. Every path is relative to the base: the map has no off-site entries.
- With no `documentationUrl` at all, nothing resolves and **every** help affordance hides at once.

`documentationUrl` is the one piece of configuration: the environment file gives the build's value,
and the backend's `documentationUrl` web setting overrides it at runtime as an optional leaf of the
web-settings overlay, so repointing the whole help system at another host — a deployment's own copy
of the manuals — is a settings change, while the anchors stay fixed. See [platform.md](platform.md)
for the overlay itself.

### Where the keys live

In `help-urls.json`, and nowhere else: the same map in every build configuration, production
included, and in every country's build. Until it moved there, the map was the `helpUrls` block of
each environment file, which left a production build with five keys; `AppConfig.helpUrls` is now
deprecated and ignored, so a country file that still carries the block compiles and changes nothing.
The block is excluded from the
web-settings overlay as before, so its leaf names never collide with a setting's.

The map is JSON so that the guides' build can read it as it is: each value is a page of the guides
and an anchor that page must carry. `fe/scripts/help-urls.test.mjs` (`npm run test:guards`) holds
the code to it: it fails when a section id the code writes is not in the map, when a map key is used
nowhere, when a value is not a page and anchor, and when a section computed at runtime appears in a
place it does not know.

### Adding a help link

1. Pick the anchor in the guides. A target the map names needs an explicit id in the guides' source
   (`[#id]` on the line above the heading), so that rewording the heading does not move it.
2. Add the id to `help-urls.json`, with the page and anchor relative to the documentation base.
3. Declare the section: route `data`, a descriptor `helpSection`, or `section=` on the anchor, as a
   literal, which the guard reads. A section computed at runtime is listed in the guard's `COMPUTED`
   with where its ids come from.
4. Run `npm run test:guards`, and add the row to the key catalogue below.
5. Any spec that renders a component now hosting a help anchor must provide `APP_CONFIG` and a Router
   stub carrying both `events` and `routerState.snapshot.root` — the service reads both eagerly. See
   [testing.md](testing.md).

No country action is needed: the map reaches every country with the base product.

## Key catalogue

All 42 keys, each declared by a surface. The Anchor column is the id the key opens on the manual's
page; it is the key itself for all but three: `editor-start`, `admin-manual` and `sysadmin-manual`.

### `editor-manual/manual.html`

| Key                              | Declared by                                                                 | Anchor                                    |
| -------------------------------- | --------------------------------------------------------------------------- | ----------------------------------------- |
| `home`                           | route `''`                                                                  | `home`                                    |
| `messages`                       | route `messages`                                                            | `messages` — the five view modes share it |
| `message-details`                | message details dialog                                                      | `message-details`                         |
| `message-tags`                   | tags dialog                                                                 | `message-tags`                            |
| `print-messages`                 | print dialog                                                                | `print-messages`                          |
| `e-mail-selection-action`        | mail dialog                                                                 | `e-mail-selection-action`                 |
| `my-mails-action`                | my mails dialog                                                             | `my-mails-action`                         |
| `report-action`                  | mailing-list reports dialog                                                 | `report-action`                           |
| `sort-area-action`               | sort-area dialog                                                            | `sort-area-action`                        |
| `compare-messages`               | comparison dialog                                                           | `compare-messages`                        |
| `import-action`                  | import dialog                                                               | `import-action`                           |
| `update-selection-status-action` | status-update dialog                                                        | `update-selection-status-action`          |
| `editor-start`                   | route `editor` (the start screen)                                           | `blank-editor-page`                       |
| `editor`                         | routes `editor/edit/:id`, `editor/edit`, `editor/copy/:id[/:referenceType]` | `editor`                                  |
| `status-editor-page`             | route `editor/status/:id`                                                   | `status-editor-page`                      |
| `comments-editor-page`           | route `editor/comments/:id`                                                 | `comments-editor-page`                    |
| `history-editor-page`            | route `editor/history/:id`                                                  | `history-editor-page`                     |
| `message-template-execution`     | route `editor/execute-template`                                             | `message-template-execution`              |
| `position-editor`                | geometry editor default                                                     | `position-editor`                         |
| `firing-exercise-schedule`       | route `schedule`                                                            | `firing-exercise-schedule`                |

### `admin-manual/manual.html`

| Key                      | Declared by                                                                                                | Anchor                   |
| ------------------------ | ---------------------------------------------------------------------------------------------------------- | ------------------------ |
| `admin-manual`           | the area overview route                                                                                    | `admin-page`             |
| `charts`                 | section descriptor                                                                                         | `charts`                 |
| `areas`                  | section descriptor                                                                                         | `areas`                  |
| `publications`           | section descriptor (covers the series list, `publications/:seriesId` and `publications/one-off/:seriesId`) | `publications`           |
| `publication-categories` | section descriptor                                                                                         | `publication-categories` |
| `sources`                | section descriptor                                                                                         | `sources`                |
| `users-contacts`         | section descriptor                                                                                         | `users-contacts`         |
| `mailing-lists`          | section descriptor                                                                                         | `mailing-lists`          |

### `sysadmin-manual/manual.html`

| Key                  | Declared by             | Anchor               |
| -------------------- | ----------------------- | -------------------- |
| `sysadmin-manual`    | the area overview route | `sysadmin-page`      |
| `message-series`     | section descriptor      | `message-series`     |
| `domains`            | section descriptor      | `domains`            |
| `promulgation-types` | section descriptor      | `promulgation-types` |
| `firing-schedules`   | section descriptor      | `firing-schedules`   |
| `dictionaries`       | section descriptor      | `dictionaries`       |
| `parameter-types`    | section descriptor      | `parameter-types`    |
| `script-resources`   | section descriptor      | `script-resources`   |
| `categories`         | section descriptor      | `categories`         |
| `print-reports`      | section descriptor      | `print-reports`      |
| `mail-queue`         | section descriptor      | `mail-queue`         |
| `integration`        | section descriptor      | `integration`        |
| `settings`           | section descriptor      | `settings`           |
| `batch-jobs`         | section descriptor      | `batch-jobs`         |

The SECOM section (`/sysadmin/secom`) has no key and shows no help link: nothing about SECOM or
S-124 is in the guides yet, since neither is in production and the standards are still changing.
Its key comes back with its chapter.

## Screens with no chapter of their own

- **The Areas and Charts geometry dialogs.** Both embed the shared geometry editor without
  overriding `helpSection`, so their `?` sends an administrator to the editor manual's Position
  Editor chapter. The admin manual's sections on a chart's and an area's extent describe the
  buttons that open the dialog and refer to that chapter for the rest.
- **SECOM.** Not in the guides yet, so the section has no key and no `?`.
