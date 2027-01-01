# Messages

The Messages area (`/messages`) is the reading surface for maritime safety messages: one search, five
ways of looking at its result, and every bulk action an operator performs on messages. It is the only
top-level area with **no role requirement** — anonymous visitors reach all five views, and the backend
decides what they may see. Source: `ui-apps/admin/src/app/features/messages/`.

Other features may import from `features/messages` (it is the one-way hub); it imports from no other
feature. See [../architecture.md](../architecture.md).

## Route shape and view modes

`/messages` is one shell route (`messages.routes.ts`) whose children are the five view modes, each
lazy-loaded. `''` redirects to `table`, and `**` falls back to `table`.

| Path                 | View     | What it is for                                                           |
| -------------------- | -------- | ------------------------------------------------------------------------ |
| `/messages/table`    | Table    | Six columns (ID, Dates, Title, Areas, Actions, Selection); the default   |
| `/messages/grid`     | Grid     | Thumbnail-first cards for visual triage — recognising a message by shape |
| `/messages/details`  | Details  | Full rendered message per row, with a map thumbnail                      |
| `/messages/map`      | Map      | Results drawn on an OpenLayers map; panning is a real spatial filter     |
| `/messages/selected` | Selected | A projection of the current selection — no search runs here              |

**Below `md` the table gives way to the Details view.** Its six columns do not fit, so
`MessagesTableView` renders `MessagesDetailsView` in its place (the owner's ruling of 2026-12-31). The
address stays `/messages/table`, so a link opens on any screen and turning the phone brings the table
back. The narrow bar names the Details view there and does not offer Table. From `md` up to `xl` the
table stands, drawn tighter: less padding, dates that wrap, and long words of titles and areas that break
when nothing else gives room. Without that the cog and the star were pushed past the edge of a phone on
its side and of a tablet held upright, where the layout cuts them off.

The shell route provides three things every child depends on, and the app would misbehave without
them: `TAG_SELECTION_STORE` → `LastTagSelectionService`, `MessageTagActionsService`, and
`MESSAGE_TAGS_DATA_SOURCE` → `TagsApiService` (the token's root default returns empty arrays, so
without this override the tag filter would silently never find a tag). A `drawerUnsavedChangesGuard`
covers leaving the area with a dirty drawer open.

`MessagesShellFacade` derives the view-mode policy from the URL alone:

- `showFilter` — false only on Selected, so that view has no filter panel (the filter and action
  dropdowns stay in the tab strip everywhere).
- `requiresSearch` — false on Selected **and** off the area entirely. The list facade is an
  app-lifetime singleton, so this flip is what re-runs the search when you come back from the editor.
- `maxPageSize` — 1000 in map view, 200 everywhere else.

Every view-mode tab link uses `queryParamsHandling="preserve"`, so switching views keeps the filter.

A switch between views that runs no search — Table, Grid, Details and Selected share the loaded list,
so only a switch to or from Map searches again — is made to answer the click as a search does, not
after the new list stands (the browser paints nothing while a task runs):

- The shell route's `canActivateChild` guard (`paintBeforeView`) lets the next view replace the one on
  screen only after one painted frame, and the tab strip marks the tab a navigation is on its way to
  (`Router.currentNavigation()`), not the one `routerLinkActive` would mark when it has ended. The first
  frame after a click shows the clicked tab as chosen.
- A list view renders no rows until it has been painted once (`paintedOnce()` in
  `shared/utils/next-paint.ts`): it shows what it shows while a search is under way — its header and
  `MessageListStatus`'s bar (`[pending]`) — and builds its rows, still in one go, in the task after.

A page that is not visible waits for neither, since it paints no frames. Query-only navigations (a
filter change) do not run the guard.

## Filter model

`MessagesFilterFacade` (root-scoped) holds **sixteen named filters**. Each is a typed value slice plus
an independent `enabled` flag, so switching a filter off and on again restores what was in it:

`domain`, `messageSeries`, `text`, `type`, `status`, `tag`, `publication`, `promulgationType`, `user`,
`comments`, `reference`, `aton`, `chart`, `area`, `category`, `date` — plus `sortBy` / `sortOrder`.

Enabling and clearing are separate operations: `setEnabled(name, false)` resets the slice **and**
disables it, `clearFilter(name)` does both explicitly, `setSliceValue` writes a value without touching
the flag. Panels read `facade.slice(name)` and `facade.enabled(name)`; both are memoised per name, so
reading them in a template is free.

Two behaviours worth knowing:

- Switching a filter on **from the menu** sets `panelFocusRequest`, and a single-field panel takes the
  caret when it appears. Restoring the same filter from a URL or a saved filter deliberately does not.
- One `effect` mirrors the `domain` slice into `DomainService.searchDomain`. That is the single source
  the type/status option sets and the public-search mask derive from, so every writer (URL restore,
  saved filter, clear-all, toggling the filter off) keeps them correct.

`aton` has model, serializer and URL support but **no UI** — the parameter round-trips opaquely and the
filter menu skips it. Do not document an AtoN field to users.

## Filter ↔ URL contract

`messages-filter-params.serializer.ts` is the single source of the URL contract. The filter state _is_
the URL: what a shared link carries, and what a saved filter stores verbatim. The table is that form,
which the backend search, saved filters, print and export use; the address differs in two keys
(`MessagesFilterUrlSync`): `messageId` appears as `refMessageId` and `domain` as `searchDomain`.

| Parameter                                                 | Shape            | Notes                                                       |
| --------------------------------------------------------- | ---------------- | ----------------------------------------------------------- |
| `domain`                                                  | scalar           | `domainId`; unresolvable ids are held and retried           |
| `query`                                                   | scalar           | free text                                                   |
| `mainType`, `type`                                        | scalar, repeated | `NW`/`NM`; one `type` per checked message type              |
| `kind`                                                    | scalar           | `CANCELLATION` only (the Type filter's chip); never with NM |
| `status`                                                  | repeated         | masked outbound in public search (below)                    |
| `tag`, `publication`, `promulgationType`                  | repeated         | opaque ids                                                  |
| `username`, `userType`                                    | scalar           | `CREATED_BY` / `UPDATED_BY` / `LAST_UPDATED_BY`             |
| `comments`                                                | scalar           | `ANY` / `OWN` / `ANY_UNACK` / `OWN_UNACK`; empty is omitted |
| `messageId`, `referenceLevels`                            | scalar           | the reference filter; levels clamped to 0–5, default 1      |
| `aton`                                                    | repeated         | opaque, no UI                                               |
| `chart`                                                   | repeated         | chart **numbers**, not numeric ids                          |
| `messageSeries`                                           | repeated         | `seriesId`                                                  |
| `area`, `category`                                        | repeated         | numeric ids                                                 |
| `fromDate`, `toDate`, `dateType`                          | scalar           | epoch ms; `dateType` emitted only with at least one date    |
| `sortBy`, `sortOrder`                                     | scalar           | emitted only when they differ from the domain default       |
| `zoom`, `lon`, `lat`, `minLon`/`minLat`/`maxLon`/`maxLat` | scalar           | map view only                                               |

Rules the contract depends on:

- Keys are emitted in deterministic alphabetic order; repeated keys keep the user's input order.
- A filter contributes nothing unless it is enabled **and** holds a value. Page and page size are never
  in the URL.
- Map parameters are **written** only in map view but **parsed** unconditionally, so map → table → map
  preserves the extent while a `/messages/table` link never carries a stale one.
- Opaque ids hydrate later: the field components resolve `tag`, `publication`, `chart` (by number),
  `messageSeries`, `area` and `category` against the backend and write the resolved entities back into
  the slice. A tag restored from a URL is a stub branded `_placeholder: true` until it resolves; the
  chip shows only its id until then. See `EntityFilterPanelBase.writeValue`, which deliberately skips
  the echo guard so hydration is not mistaken for a no-op.

Changing a parameter name silently invalidates every saved filter. Treat the table above as a public
API.

The reference filter's picker (`MessageIdField`) searches `search-message-ids`, which matches a typed
string by database id, short id or free text and says which one hit; the field shows that match type
beside each suggestion. It waits for three characters and **always** sends an explicit `deleted` flag
rather than leaning on the backend default (`false` today), because this filter never wants deleted
messages. The same field
serves the comparison dialog, which opts into deleted messages, and the editor's References rows,
which set `allowTypedId`: the id stays editable text and the typed text is no suggestion. For a guest (no USER role) the backend
matches published, cancelled and expired messages only and ignores `deleted`.

### The `messageId` collision

`messageId` means two different things: the reference filter's backend key, and the details dialog's
deep-link key. `MessagesFilterUrlSync` resolves this by renaming the filter to **`refMessageId`** on
the URL (restoring `messageId` only for the backend request) and skipping `MESSAGE_ID_QUERY_PARAM` in
both sync directions — inbound so opening the dialog does not refetch the list with a one-message
filter and wipe the scroll position, outbound so a filter change does not close the open dialog.

### The `domain` collision

`domain` is also the session-domain deep link, which the application reads once when it starts
(`DomainService.bootstrap`, see [shell and auth](./shell-and-auth.md)). Were the Domain filter written
as `domain`, opening a bookmark of a filtered list would make the filtered domain the current one. The
URL sync therefore writes the filter as **`searchDomain`** and reads it back as `domain`; an inbound
`domain` is the deep link, already used at start-up, and never reaches the filter. A `domain` on a
Messages address leaves at the first filter change, since the sync replaces the query.

The URL sync writes with `replaceUrl: true` after a 200 ms debounce and canonicalises its own output
to recognise and skip the echo of its own navigation.

## Anonymous and public masking

Two independent masks, with deliberately different semantics.

| Filter     | When the viewer is browsing publicly                                                                                                                                                    |
| ---------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `status`   | `effectiveStatusFilter` and the serializer strip anything outside `PUBLISHED_MESSAGE_STATUSES` (`PUBLISHED`, `EXPIRED`, `CANCELLED`). The user's checkbox selections survive in the UI. |
| `comments` | Offered, shown, counted and sent only with the domain role below. Accepted inbound and kept in the state without it, so the choice applies once the role is there.                      |
| `user`     | As `comments`, but inbound `username` parameters are discarded entirely while logged out, and logging out clears the slice. A session-less "my messages" has no meaning.                |

"Browsing publicly" is `DomainFacade.searchPublicMessages()`: true when the viewer lacks the backend's
`user` role in the session domain (`AuthFacade.hasDomainUserRole`: the client role on the session
domain or on the base client; signed in alone is not enough) **or** when the chosen search domain
differs from the session domain.

The `user` and `comments` filters need that same `user` role in the session domain, because the backend
ignores both for everybody else: `MessagesFilterFacade.enabled()` answers false for them without it,
so the menu, the panels, the count and the request leave them out together. Their values are left out,
not erased: at start-up the address is read before the role is known, and an editor's bookmark would
lose them. While the role is missing, a change of another filter writes the address without them.

Frontend gating is affordance only. The backend re-validates every call — see
[../backend-api-notes.md](../backend-api-notes.md) for the search endpoint's own defaults and traps.

## Domain-driven filter visibility

The search domain (the `domain` filter, falling back to the session domain) decides what the filter can
offer: the NW/NM switch appears only when the domain has series of both main types, a per-type checkbox
appears only when some series supports that type, and the area / category / series pickers are narrowed
to that domain, by typing and in the tree alike. With no domain resolved at all, everything is permissive. The domain also supplies the
default sort — its `messageSortOrder`, falling back to `AREA ASC` when the domain configures none or an
unparseable value — which is why `sortBy`/`sortOrder` are omitted from the URL when they match it.

The area and category fields (`TreeEntityField`, also in the editor) ask for their tree with the same
`domain` as their search: `GET /areas/area-roots` and `GET /categories/category-roots` then hold what
that search finds, and a parent it does not find only as the way to an entry below, marked
`offered: false` and not tickable. Without a `domain`, as the administration pages and the domain editor
ask, the trees are whole. The tree picker reports only the chosen entries its tree holds, so the field
puts back the others: a message keeps a category that is inactive or belongs to another domain when
another one is ticked. The price is that no list can be filtered by such a category from the tree.
After a switch of language both fields look up the names their chosen entries lack, for the labels
alone; the value the field holds stays as it was.

The Type filter also offers a _Cancellation warnings_ chip beside the NW types: it lists the
cancellation warnings Niord published when warnings were cancelled (`kind=CANCELLATION`), one kind at
a time, since the backend lists warnings when no `kind` is sent. Notices to Mariners have none, so a
switch to NM, or to _All_ where the NW types are hidden, turns the chip off; while it is on, the chip
shows whatever the main type, so it can always be turned off again.

## Named filters (saved searches)

`NamedFiltersFacade` is root-scoped and lazily gated: the `httpResource` URL stays `undefined` until
the user holds the `user` role in the session domain (the server refuses the saved filters without it)
**and** the filter dropdown has been opened once, so logging out returns the resource to idle with no
manual reset. Reads go through `hasValue()` because `value()` throws in the
error state.

- A saved filter stores the serialized query string verbatim; applying one runs it back through
  `applyQueryParams`, which restores the whole filter set — and deliberately does **not** request panel
  focus.
- Applying respects the same anonymous rules as a pasted link: a saved `username` is dropped for a
  logged-out viewer, a saved `comments=OWN` is kept but contributes nothing until they log in.
- Saving requires a non-blank name; deleting asks for confirmation naming the filter. Both re-fetch the
  list rather than patching it locally.
- Anonymous visitors see no saved filters, and **Clear all filters** / **Save current filter** are
  disabled for them. A signed-in user without a role in the session domain sees no saved filters
  either and cannot save one, but can clear the filters.

## Search pipeline

`MessageListFacade` merges four drivers into one `switchMap`ped search: filter-driven, load-more, retry
and refresh.

- The filter branch debounces 100 ms, then `distinctUntilChanged`, and **only then** filters on
  `requiresSearch`. That order is load-bearing: `requiresSearch` goes false when no message view is
  mounted, and that key must still reach the comparator so returning to a view refetches a list whose
  filter never changed. The compared key is `{ params, requiresSearch, isMap, lang }` — the active UI
  language is part of the request identity, because list results are translated server-side and a
  payload fetched in one language is never reused in another.
- An `effect` clears list/total/page synchronously when `isMap` flips, so the transition never shows
  stale rows. Switching between table, grid and details keeps the loaded result — those three share it.
- Map mode requests 1000 rows and adds `viewMode=map` + `includeNoPos=true`; neither flag is in the
  URL, so the same link pasted into a table view genuinely returns a different result set. Dropping
  `includeNoPos` silently loses messages without geometry from the map.
- **Load more** appends the next page and re-asserts the server total; its label reads
  "from – to of total" with locale-formatted numbers, and it hides once everything is loaded or while
  an error is pending (a failed page must be retried, never skipped, so the loaded range has no gap).
  When a further page failed (`moreFailed`), the error banner with **Retry** stands in the button's
  place, at the end of the rows; when the first page failed, it stands above the list. Either gives the
  backend's reason for a refusal (a 4xx with a `detail`), but not one the publication chip already gives.
  **Retry** re-issues exactly the failed request, keeping accumulated pages.
- **Refresh** reads the current search again from page 0 and replaces a read still running, which may
  have been answered before the change that asked for the refresh.
- After every successful search, selected messages present in the result have their stored snapshot
  refreshed.
- Results are grouped into `GroupedMessageEntry` rows carrying an `areaHeading` when the top area
  changes; this only happens while sorting by `AREA`. The heading area is found by climbing at most two
  levels up from the message's first area; messages with no area group under `NO_AREA_SENTINEL_ID`
  (`-999999`), rendered as the translated label "General".
- The empty state distinguishes zero rows with total 0 ("no matches") from zero rows with a non-zero
  total ("N matches").
- An answer marked `indexIncomplete: true` (a free-text search the backend ran while its text index
  was still being built after a restart or a re-index) is shown as it came, and `MessageListStatus` shows a warning
  (`messages.list.indexIncomplete`) above the result in every view that holds it, Table, Grid,
  Details and the map's result list, inside a `role="status"` region that stays in the page. Each
  answer of page 0 sets the facade's `indexIncomplete` anew, so the warning goes with the next answer
  without the mark; an appended page (load more) keeps it while any page on screen carried it; a
  failed search leaves it as it was. The other searches of the same endpoint show no
  warning: the publication include dialog's message lookup (free text on the message id), and the
  area-sort dialog and the home page (no free text). The print, export and mail of the list search on
  the server: the printed PDF carries a line at its top that says messages may be missing; for the
  mail and the export, which carry no mark, the action menu hands the list's mark on: the mail dialog
  shows the same warning above its form, the dialog described by it so a screen reader announces it
  on open, and Export and Export selection ask first, with the warning
  in a neutral confirm, and export only when it is accepted.

A **publication filter refusal** is reported per chip, not as a broken list: a `400` whose
`error.code` starts with `PUBLICATION` is matched by prefix (not an enumeration) and its server message
rendered under the publication chip. As a list-level failure it would read "search is broken"; unsaid
it would read "this publication contains nothing", which is worse because it looks like an answer. What
a publication resolves to is defined in [../publications/domain-rules.md](../publications/domain-rules.md).

The filter offers open issues as well as published ones. For staff an open issue gives the messages it
holds at that moment, by the rule its own page and its count use, so the list, its print and its export
move with it; for anybody else it is refused like an id nobody has.

The first search does not wait for opaque ids to hydrate: a search fires as soon as the filter settles,
and the pickers write the resolved entities back afterwards.

## Selection

`MessageSelectionService` is root-scoped and in-memory only.

- Selection survives filter changes, new searches, view switches and domain switches. It is **never**
  persisted, so a page reload empties it — deliberate.
- It stores a snapshot of each message, not just an id, so the Selected view can render messages that
  have dropped out of the current result.
- Selection is keyed by `Message.id` (the backend UUID), never `shortId`.
- Anonymous visitors can select; it is the downstream actions that are gated.
- "Select all" from the action menu adds every **loaded** message (`selectLoaded`) — never the whole
  backend result set, which matters once paging is active. The table's header star is a toggle
  (`toggleAllLoaded`): anything selected clears everything, otherwise it selects all loaded.
- After a bulk status update the snapshots take the status, the ID, the number and the publish dates
  from the backend's answer (`applyStatusUpdates`), because a message whose new status drops it out of
  the filter would otherwise keep a stale badge and no ID. Their texts stay: the answer holds every
  language, the list one. After a status change refused with a plain 409, the snapshots of the messages it
  named take the same fields from a fresh read of each.

## The five views

**Table.** Six columns: ID, Dates, Title, Areas, Actions, Selection. Sortable: ID, Dates, Areas —
Title is not. The Dates header is a split control: its label sorts by the date type currently shown,
its dropdown switches which date set the column displays (Event / Publish / Follow-up). Switching the
displayed type is presentation-only and does not re-issue the search; it persists per browser under the
`dateColumnType` localStorage key and is deliberately not in the URL. Choosing a date sort anywhere
(the action menu, for instance) moves the column to match. Area heading rows appear only while sorting
by area.

**Grid.** A responsive card grid, thumbnail-dominant. A card carries the thumbnail, the ID badge, the
title and the parts' HTML — no charts, publication, source, references or attachments, and part subject
headings are suppressed. Area headings span the full row. A small dimmed flag follows the title when the
message's first description language differs from the UI language; it is decorative (empty `alt`) and its
path comes from the configured language list.

**Details.** Three tracks per row: a 220×170 map-image thumbnail (`/message-map-image/{id}.png`) that is
the row's link and its single tab stop, the rendered message body, and the per-message cog. An
`originalInformation` message shows a star above the body. Below `md` the row stacks into one column.

In Grid and Details the selection star lies over the middle of the thumbnail, hidden until the card or row is
hovered or holds the focus, or the message is selected. Where there is no hover (`@media (hover: none)`) it
always shows: dark on a light disc beside the middle, clear of the symbol of a message with one position, and
in the middle once the message is selected.

**Map.** One full-bleed OpenLayers map with the message layer, optional chart and area overlays (each
visible only when that filter is enabled and non-empty), a hover tooltip and the layer switcher. A
left-column overlay carries the map-extent chip, the collapsible result-list panel (collapsed by
default; its heading says "partial" when fewer messages are loaded than the reported total) and the
switcher. Clicking a feature or a result row opens the details dialog; clicking never toggles
selection. Rows without geometry are listed but have no zoom button. Result rows carry the same dimmed
language-mismatch flag as the grid cards — the cue is implemented separately in each of those
components. Initial view = the current map extent (restored from the URL or carried over from the last
pan/zoom), else the domain's configured centre and zoom, else the deployment config's map defaults. For
symbology and layer mechanics see
[../map-portrayal.md](../map-portrayal.md).

**Selected.** The selection, rendered with the same row component as Details. No search, no paging, no
loading bar, no error banner, no area grouping. Every star is filled; clicking one removes that message.
There is no clear-all inside the view — the count badge and its inline × live in the tab strip.

Rows and cards in the table, grid, details and selected views are real links (`appRowLink` /
`appRowLinkAnchor`) carrying `?messageId=` with `queryParamsHandling: 'merge'`, so a modifier or middle
click opens the message in a new tab while a plain click runs the in-page activation. The map view's
result-list rows are plain buttons that open the dialog directly — no href, no new-tab behaviour.

## Message details dialog

A right-hand drawer over the current messages route, addressed by `?messageId=<id>`. Presence of the
param **is** the open state — `MessageDetailsDialogService.rootMessageId` mirrors
`Router.routerState.root.queryParamMap` and `isOpen()` is just `rootMessageId() !== null`. The service
is root-scoped, so it must not inject `ActivatedRoute` (that would resolve to `/` and wipe the active
route on every open); it navigates with empty commands, no `relativeTo`, and
`queryParamsHandling: 'merge'`.

- **Prev/next** walks a navigation context — an id list snapshot frozen by the opener at `open()` time.
  Each view supplies its own (the current result page; the Selected view supplies the selection).
  Arrow navigation uses `replaceUrl: true` so arrowing does not pile up history; open and close use
  `replaceUrl: false`, so one Back press undoes an open.
- **Drilling** into a referenced message pushes onto an in-memory stack that is never written to the
  URL. A refresh restores the root message and discards the drill — a shared link points at one
  message.
- The two navigation modes are mutually exclusive: prev/next shows only when the root is in the
  supplied context **and** the drill stack is at depth 1; Back shows only at depth > 1. Opening from a
  deep link or a map popup therefore shows no arrows.
- The embedded map is hidden when the message has no geometry **and** when the message carries an
  attachment with `display === 'ABOVE'` — that attachment claims the same slot.
- The dialog owns its own `MapShellService` provider so its map can never inherit another view's shell.
- A `null` body from the backend is a distinct state from a fetch error: `null` renders an in-drawer
  "not found" warning and leaves the drawer open; an error raises a toast, keeps the drawer open and
  renders no body. A refusal (401 or 403, as a guest's link to a message that is not public gets) counts
  as not found: the warning, and no toast, since a retry cannot succeed. The last resolved message is
  retained only across the loading window of prev/next and drill, so the map does not unmount while the
  next message loads.
- **The content language is the drawer's own.** The footer's `<app-language-toggle>` (rendered only
  when the deployment has more than one message language; one button per language with its flag and
  code, as the editor's live preview has, and no icon in front) writes `contentLang`, a `linkedSignal` over
  the application's language — the deployment's default message language when the application runs
  in one no message is written in — so an untouched drawer reads as the rest of the application. It is
  the lookup's `lang` and the renderer's `[language]`, so a toggle refetches the one message; it is
  never written to the URL. It holds across prev/next, a drill and the tag manager's hand-off, and the
  close effect sets it back. The rendered message carries `lang` = the language **served** (the one
  desc's `lang`), not the button's: asked for a language the message has no version in, the backend
  serves another, and the renderer then draws that language's dimmed flag after the title
  (`foreignLanguage`), the mark the lists use. Field labels, part-type labels, the reference suffix,
  "Published" and dates stay in the application's language, and Print keeps its own language select.
- **A toggle does not touch the map's geometry.** The map layers are bound to `mapMessage`, a
  `computed` over `message()` with id equality: the same message in another language is a new object
  with the same features (a feature carries its position names in every language), and binding it
  would redraw the layer and fit the view again, undoing the reader's pan and zoom. The labels layer
  takes the language as its own input (`[language]`, default the application's) and renames the
  positions from the features it already has.
- The selection star acts on the message currently **displayed** (a drilled reference included) and
  matches on the loaded message's UUID, because a reference drill navigates by the id the reference
  holds, which is a short id for most. The snapshot
  it stores is the displayed object, which holds the one description of the language the drawer shows:
  a message starred while the drawer shows another language than the application's is listed in that
  language in the Selected view and the bulk status dialog, until a search that finds it replaces the
  snapshot (`refreshSnapshotsFromSearchResults`).
- The tag manager is also a right drawer and drawers never stack. Opening it captures the full
  navigation snapshot (root id, prev/next context, drill stack), closes the details drawer and restores
  exactly that state — drilled reference included — when the manager closes.

## Per-message menu

The cog on a row/card and inside the dialog (`MessageDetailsMenu`) acts on **one** message; the toolbar
action menu acts on the result set or the selection. Both are on screen at once.

In the table, grid, details and selected views the cog is `MessageRowMenu`: until it is first used it
is only a stand-in button — `MenuTrigger`'s markup with the attributes CDK gives a closed menu's
trigger — and the first click, Enter, Space or Down/Up arrow puts `MessageDetailsMenu` in its place and
opens it with the focus CDK's own trigger would give it. A list builds a row for each of up to a few
hundred messages and the menu of one of them at most is opened, and the full menu (a CDK trigger with
a document listener, the items, the tag lookup and a complete tag picker) was about a quarter of the
time a table took to build. The dialog uses `MessageDetailsMenu` directly.

| Item                                           | Shown when                                                                                                                 |
| ---------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| Edit                                           | `hasDomainUserRole` **and** the message's series is editable in that domain                                                |
| Copy                                           | the `editor` role **and** `hasDomainUserRole` in a session domain that has message series; never on a cancellation warning |
| Print                                          | always — including anonymous readers; the print endpoint serves a public PDF                                               |
| Add to tag… / Add to _last tag_ / Remove from… | `hasDomainUserRole` (the `user` role in the session domain)                                                                |

Opening the editor is open to anyone with the `user` role in the session domain that owns the series: a
plain user lands on a read-only working copy and can still comment. Mutation is gated inside the editor,
not by hiding Edit — see [editor.md](editor.md). A user who is signed in without a role there is not
offered Edit, since the backend refuses them the message for editing.

Copy does not ask that the message belong to the session domain: a copy is a new message of the session
domain, and `copy-message-template` clears the main type, type and series that domain does not have. This
is how a Notice to Mariners is based on a Navigational Warning found with the Domain filter.

A cancellation warning is known by its `kind`, which the backend sends with the list rows and the message
window to the users of the current domain.

The message's current tags are fetched **lazily, on first open, and re-fetched on every subsequent
open** (an `openTick` counter drives the `httpResource`). Without that, a list of N rows would fire N
tag requests on mount, and "Remove from…" would go stale after a bulk tag change elsewhere. That fetch
sends `locked=false`, so a locked tag never appears under "Remove from…" either, even when the message
is in one. Remove is a
submenu so the top-level menu height cannot grow with the tag count; a disabled "Loading…" child stands
in while the fetch is in flight, and the parent disappears entirely if the message is in no tags.

Role checks go through `AuthFacade.hasRole` and `hasDomainUserRole`, which read the resource roles on
the session domain and on the base client — so Edit, Copy and the tag items appear and disappear as the
user switches domain, with no reload.

## Action menu (toolbar)

`MessagesActionMenu` builds its items from login state, role and selection size. "Domain role" is
`AuthFacade.hasDomainUserRole`, the backend's `user` role in the session domain: every item gated on it
reaches an endpoint that asks for that role (the selection's temporary tag, the tags, the mailing-list
reports), so a signed-in account without it is not offered what would be refused with 403.

| Item                                                          | Condition                                                                           |
| ------------------------------------------------------------- | ----------------------------------------------------------------------------------- |
| Print (current search)                                        | always; greyed out when the search found nothing (`MessageListFacade.foundNothing`) |
| Print selection                                               | domain role **and** selection > 0                                                   |
| Mailing-list report                                           | domain role                                                                         |
| Send selection by mail                                        | `editor` **and** domain role **and** selection > 0                                  |
| Add / Remove selection to/from tag                            | domain role **and** selection > 0                                                   |
| Manage tags…                                                  | domain role                                                                         |
| Select all                                                    | always                                                                              |
| Clear selection                                               | selection > 0                                                                       |
| Compare                                                       | exactly 2 selected                                                                  |
| Export results                                                | domain role                                                                         |
| Export selection                                              | domain role **and** selection > 0                                                   |
| Import                                                        | `admin` or `sysadmin`                                                               |
| Update status                                                 | `editor` **and** selection > 0                                                      |
| Sort area messages                                            | `editor`                                                                            |
| Sort by (Areas, ID, Event date, Publish date, Follow-up date) | always                                                                              |

Tag management is reached only from here — there is no standalone Tags toolbar button. The sort
button on an area heading follows the same rule as Send selection by mail: `editor` **and** domain role,
since it too starts with a temporary tag; and at least one message under the heading must belong to the
session domain (see Area sort below).

## Message tags

A tag is `{ tagId, name, type: PRIVATE|DOMAIN|PUBLIC, expiryDate?, messageCount, locked }`. Visibility
is **backend-enforced and never filtered client-side**: private to its owner, domain to the matching
session domain, public to everyone. A consequence to live with: a tag picked in one domain may not
exist after switching.

A public tag of **another domain** carries `otherDomain: true` in the answers of the three tag reads
(`/tags/search`, `/tags/tag/{ids}`, `/tags/message/{uid}`). It can be read and filtered by, but the backend
refuses any change of it with 403, so the picker's `add` mode, "Remove from…" in the message's menu, and the
single-tag field of the import and of the firing area messages (`changesTag`) leave it out, and the tag
manager lists it with Duplicate only. The rule is the backend's
(`MessageTagService.belongsToAnotherDomain`); the client reads the mark and never compares domains.

**Tag picker** (`TagPicker`, an anchored popover) serves every tag surface in two modes:

- `add` — a membership editor for the target messages. Each row's checkbox is checked (all targets in
  the tag), indeterminate (some) or unchecked; toggling fires the idempotent add/remove immediately,
  optimistically, and reverts that one row if the call fails. **Locked tags are excluded** (`locked=false`
  on every add-mode fetch) because they can neither gain nor lose messages. `membershipOnly` narrows the
  list to the tags the selection is already in — the "Remove from tag…" flavour.
- `filter` — owns no state; the consumer passes `selectedIds` and applies each `toggled` event live.
  Locked tags **are** listed and selectable here, and the mode works for anonymous users. Its
  **Manage** link, which opens the tag manager, is offered with the domain role only, as
  **Manage tags…** is: the tag writes ask for that role.

This picker, the tag manager and the single-tag field (`app-single-tag-field`: the import, the test of a
print report, the firing area messages) ask for `TAG_SEARCH_LIMIT` (1000) tags, the backend's own maximum;
without a limit it answers 100. An answer that long may have been cut, and all three then say so
(`messages.tags.truncated`) and point to the search by name, which runs on the backend.

Scope chips (private / domain / public) multi-select; none selected means all scopes; the private chip
exists only for logged-in users.

**Last-tag shortcut.** Picking a tag in add mode stores it as the last selection in `sessionStorage`
(`niord.lastTagSelection` + `niord.lastTagDomain`). A locked tag is never stored. The memory is keyed by
domain — read back under a different session domain it returns nothing — and is cleared outright on a
domain switch. It powers the one-click "Add to _tag_" entry, which hides when nothing is stored for this
domain or when the message is already in that tag. `TAG_SELECTION_STORE` is a core token with a no-op
root default; the messages route aliases it to `LastTagSelectionService`, which is why the
domain-switch wipe lives in this feature rather than in the domain service.

**Tag manager** (`MessageTagsDialog`, a right drawer from **Manage tags…**) is CRUD only; picking
happens in the picker. Editing is inline: New is a blank top row, Duplicate is a prefilled new row with
a blank id and the lock cleared, Edit is in place. An open draft marks the drawer dirty, so closing or
navigating away is change-gated. A toast tells how a save went, also when the drawer was closed before the
answer came.

- A tag's **name is its identity and is immutable on edit** (the field is disabled); Duplicate is how
  you get a differently named copy.
- **Clear messages** empties a tag without deleting it, and is offered only for an unlocked tag with
  messages. It cannot be undone, so a shared (domain or public) tag is confirm-gated; a private one is
  cleared at once. **Delete** removes the tag and is confirm-gated; deleting the stored last tag clears that
  memory.
- A locked tag offers no edit or duplicate. **Unlock** is offered to `admin`/`sysadmin`, and to the
  owner of a private tag (the backend lists a private tag to its owner only), who may also **delete** it
  while it is locked; everyone else sees a static lock glyph. The owner's unlock is an ordinary change of
  the tag with `locked` false, since `/unlock-tag` asks for an administrator.
- A tag's **type** is changed on edit only by `admin`/`sysadmin` or by the owner of a private tag
  (the backend lists a private tag to its owner only). For a shared (domain or public) tag everyone
  else sees the type control disabled, with a hint; the backend answers 403 to such a change, and 400
  to one that would leave a tag with no owner or no domain. A refused save names the backend's reason
  in its error toast and keeps the row open. New and Duplicate take any type.
- A save belongs to the row it was sent from: that row cannot be sent again while it runs, and its answer
  closes that row only, never one opened since.
- Anonymous visitors get a read-only manager: no private chip, no New tag, no action column — they can
  still browse and pick.
- Sorting is server-side on name, type, created, expiry and message count. The table renders from a
  latched last-good result, so filtering or sorting never flashes the list empty.

There is deliberately no confirmation before removing chosen messages from a tag — re-adding undoes it.

**The list follows a tag it is filtered by.** After messages were added to or taken out of a tag that is
in the Tag filter, `MessageTagActionsService.tagContentsChanged` refreshes the list, back to its first
page. A tag that is not in the filter, and a surface with no list on screen (the editor, the Selected
tab), read nothing. When it happens depends on the surface: "Add to _tag_", "Remove from…" and **Clear
messages** refresh at once, while the tag picker waits until it is closed and its last change has been
answered, because the picker of a message's own menu sits inside the list row that the refresh may take
away. **Deleting** a tag takes it out of the filter (`tagDeleted`), and the changed filter reads the list.
Never refresh with a deleted tag still in the filter: the backend ignores a tag it does not find, and
with none left it answers as for no Tag filter at all.

## Downloads: print, mail, export, import

Every PDF and ZIP download out of this area is **ticketed**: the browser cannot attach the bearer token, so the
client fetches a fresh one-time ticket and embeds it in the URL, then navigates the browser to it. A print is the
exception to the navigation: `MessagePrintService` fetches the ticketed URL with `HttpClient` as a ticketed
request (`TICKETED_REQUEST`, see [platform.md](../platform.md#token-refresh-and-401): the same request a
navigation sends, no bearer and no domain header; kept by nothing) and saves the answer as a download,
so a print the backend cannot make leaves the page as it was and says so in a toast
(`messages.print.errorDocument`) instead of replacing the application with the backend's error document.
Tickets are never cached. The print dialog asks for a `user`-role ticket when the user
holds that role in the session domain (`AuthFacade.hasDomainUserRole`): a ticket with no role names
the user but grants none, so the backend would leave the non-public messages out of a printed
list and refuse the PDF of a single draft with 403. A guest, or a signed-in user with no role
in the session domain, asks with no role and gets the public messages. The export is offered only to a
user with a role in the session domain, and always asks for a `user`-role ticket. Actions that must act on "the current selection" server-side first bundle the
ids into a short-lived temporary message tag and pass its id — the selection ids are never posted
directly. The print, the export and the mail of a selection all name both kinds of message beside the tag
(`kind=WARNING&kind=CANCELLATION`), since a search without a kind leaves the cancellation warnings out.
See [../backend-api-notes.md](../backend-api-notes.md) for the ticket and temp-tag endpoints.

**Print** has three flows, differing only in the URL: the current search → `report.pdf` with the filter
parameters appended; the selection → the same endpoint with `tag=<temporaryTagId>`, both kinds of
message and only the `sortBy` and `sortOrder` of the filter, since the backend applies a filter beside
the tag; a single message → `message/<id>.pdf` with no filter parameters. A PDF holds at most 1000 messages
(`MESSAGE_PRINT_LIMIT`, kept equal to the backend's `maxSize`); for a longer list the dialog says so
before printing (`messages.print.dialog.truncated`). Report parameters are serialized with a `param:` prefix
and empty values are dropped. The print dialog offers report, orientation, paper size, map thumbnails
and the chosen report's free-text parameters:

- The **thumbnails checkbox appears only when the report leaves `mapThumbnails` undefined** — a report
  that sets it explicitly wins and hides the box.
- **Changing the report resets its parameters** to the new report's defaults, deliberately discarding
  what was typed: the keys are report-specific and carrying them across would apply a value to a
  differently meaning key.
- The first report is auto-selected when none is set, or when the one set is not among those offered:
  the dialog that printed a list may next print one message, whose reports are others. The selector is
  hidden whenever there is no list to choose from — a caller-supplied fixed report, or a backend that
  returns none; a user of the session domain can still print, on the backend's default. Parameter labels are backend keys rendered verbatim,
  not translated.
- A **guest** and a **signed-in person without the `user` role in the session domain**
  (`AuthFacade.hasDomainUserRole`) are offered one report and get it chosen: `public` for a list,
  `standard` for one message. The backend prints for both as for the public and refuses any other
  report with 403; it also drops map thumbnails and `param:` values, so the dialog offers neither. A
  deployment without that report gives them no report, and _Print_ stays disabled. When the person
  gets the role, by a switch of domain, the first report is picked again.
- Only `pageSize`, `pageOrientation` and `mapThumbnails` persist (localStorage `niord.printSettings`).
  The report is not stored in the browser: it is kept while the page that holds the dialog is open, and
  only as long as it is among the reports offered. The parameters are cleared when the dialog opens.

**Mail** is bulk-only — there is no per-message mail. Recipients are picked from the suggestions of
`GET /rest/users/search-emails` (`EmailAddressField`): part of a name suggests the matching users of
the user directory, and a whole e-mail address typed is suggested as it is, so a reader who is no
user can be mailed; nothing typed is taken without being picked, and there is no CC/BCC. The subject
is mandatory, the body optional. The selection travels as a temporary
tag, with both kinds of message; mail needs no ticket. Subject, body and recipients travel in the body of
`POST /rest/message-mail/send`, so a long text fits and none of it reaches an access log. Send keeps
the dialog open while the mail is posted and closes it only when the backend has queued the mail; on
a failure the dialog stays open with what was typed, and the toast names the backend's reason when
it gives one (an address that is no mail address, or more than 50 recipients).

**My mails** (`MyMailsDialog`, for a user with the `user` role in the session domain) lists the mails
the user queued in the last 7 days, from this dialog or with a comment, newest first, read from
`GET /rest/scheduled-mails/mine` each time it opens: the creation time in the domain's zone, the
subject, the recipients and the status as the sender reads it — _Sent_, _Waiting_ (pending, not yet
tried), _Retrying_ (pending after a failed attempt), _Held, not delivered_ (`HELD`) or _Not sent_
(`ERROR`, after the last retry), _Retrying_ and _Not sent_ with the mail server's last error. The
backend matches the mails on the sender address it recorded when the mail was queued; the mailing lists' mails carry none and are listed for nobody.
`MyMailsNoticeService`, attached by the messages and editor shells while they are mounted, looks at
the user's mails of the last 7 days (the dialog's period) at most every five minutes, only while a
shell is mounted and the tab is shown, and raises one warning that stays until it is closed for the
mails that ended in `ERROR` and were not yet announced; it keeps only their ids, the newest 100 in
`localStorage` (`niord.myMails.announced`), so a failure is announced once and not at every page
load (once per page load where the storage is blocked), and a look that fails is silent. Each look
is a background read (`BACKGROUND_READ` in `core/interceptors/`): the interceptor sends it only
with a token that needs no refresh, never refreshes the token for it and never drops the session
to guest on its failure, so an idle tab still ends its session at the realm's idle timeout; a look
the token is too old for is tried again every 30 seconds until the user's own work has refreshed
the token. A mail the mail filter (the `mailValidRecipients` setting) kept from reaching all of its
recipients is `HELD` — at `LOG` the backend only logs it; under a list of addresses a recipient not
on the list was redirected to the first listed address — so the dialog says _Held, not delivered_;
a held mail is no failure, so the notice does not
announce it. A system administrator can send it again from the mail queue. A mail announced as
failed, sent again and failing again is not announced a second time (its id is already stored); it
shows under My mails.

**Export** produces a ZIP: ticket, plus either the filter string or, for the selection path,
`tag=<temporaryTagId>` with both kinds of message. An archive holds at most 1000 messages
(`MESSAGE_EXPORT_LIMIT`, kept equal to the backend's `maxSize`), the first of the search in its order; when the search or the selection holds
more, a warning (`messages.export.truncated`) says so with the download and stays until it is closed.

**Import** is a ZIP upload (admin-gated) posting a two-part `FormData` — the file plus a JSON `data`
part carrying the target series, an optional tag and four flags (assign new UIDs, preserve status,
create base data, assign default series). With _preserve status_, the backend holds a verified or published
message to the publish checks of the status endpoints and imports one that lacks something as a draft, with
the reason in the job log. It starts an asynchronous batch job: the dialog shows the
backend's acknowledgement, or its reason when it refuses the archive, and **does not refresh the
list**. When a job was started, a system administrator also gets a link into the Batch Jobs monitor,
which admits nobody else.

## Bulk status update, compare, mailing-list reports

**Update status** (editor) lists the transitionable part of the selection — messages in a terminal
status are excluded because they have no valid target. Each row picks from its own valid transitions;
a "change all" control bulk-applies one distinct from→to transition across matching rows. Save confirms,
PUTs, toasts, patches the selection snapshots and refreshes the list. The wire payload keys on the
UUID. The list is one transaction on the backend: a refused item (e.g. a message another officer
changed since the dialog loaded) changes none of them, and the dialog toasts the backend's reason
(`messages.statusUpdate.toast.refused`) and stays open. After such a 409 it reads the messages of the
change again, one by one since no endpoint gives several by id, and takes over their status in its rows and
in the selection: a choice the new status does not allow is dropped, and when a status differed the list is
refreshed. A 409 that names what messages lack (below) reads nothing again. An answer that comes after the
dialog was closed is toasted and updates the selection and the list, and leaves a dialog opened since for
another selection alone. The status endpoints apply the editor's own
Verify and Publish rule (MSG10): a Verify or Publish of a message with no title, with a mandatory
channel off or without an ID in a series numbered by hand, and a Publish before the message's
publish-from date, are refused, and the 409's
`refusals` property names each refused message and its reasons. Before Save the dialog marks a row
whose list data already shows such a reason (no title; a Publish with a publish-from date still
ahead; the list carries neither channels nor numbering), but still sends it; after the 409 it marks the rows the backend
named with the backend's reasons, toasts how many were refused
(`messages.statusUpdate.toast.rowsRefused`) and stays open with the choices kept. Changing a marked
row's target drops the backend's mark. When a row of an NW message is set to Cancelled, the dialog
notes that cancelling a navigational warning in a series that numbers its messages itself publishes a
cancellation warning; a list row does not carry the numbering, so the note states the rule.

The confirm names the navigational warnings without an area that are set to Verified or Published
(`isWarningWithoutArea`, the editor's own rule; `messages.statusUpdate.noAreaWarning`), and refuses nothing.
A row selected on the map carries no areas, because the map's search leaves the details out: for those rows
the dialog first makes one temporary tag and searches it, never one read per message. When that read fails it
toasts the failure, changes nothing and keeps the choices.

**Compare** (exactly two selected, no login required) opens a two-message surface: two id pickers
(deleted messages selectable) feeding two independent loads, rendered side by side through the same
details renderer at a chosen content language, as an HTML word diff, or as a structured data diff. Side
by side, a reference's ID opens the message it points to in the details drawer, over the comparison.

**Mailing-list reports** (domain role) lists the public scheduled reports; Execute renders the report HTML
inside a sandboxed iframe — never `[innerHTML]` — and "open in new window" uses a `user`-role ticket.
The dialog is homed in this feature (with its own reports API service) so the admin → messages
dependency stays one-way.

## Area sort

Reordering messages within one area is reached from the messages views, not from the Areas admin
section. `SortAreaDialog` lists one area's messages in area-sort order and lets an editor drag rows;
each drop resolves the dropped row's new neighbours and calls `change-area-sort-order` with
after/before-id semantics, then reloads to show the authoritative order. Capped at 1000 rows.

The backend gives the moved message a value between its neighbours'. Where there is none, as between
messages without a position, which all have 0, it gets a slightly lower value than the row below the
drop, and the messages of the area that are tied with that row and listed before the drop get a lower
one still, also those the dialog does not list, so every other message keeps its place. A message created
later without a position gets 0 and is still listed after such a drop. Saving a draft or a
verified message computes its value anew, so a place it was given by hand is lost. A message only moves
within its area: the area tree comes first in the order.

Two entry points (`MessageAreaSortLauncher`):

- **From an area heading** — the contiguous run of message ids under that heading is collected into a
  short-lived temporary tag (30-minute TTL) and the dialog opens scoped to it, so a heading spanning
  mixed statuses sorts together. The search names both kinds of message beside the tag
  (`kind=WARNING&kind=CANCELLATION`), so the dialog lists the cancellation warnings under the heading
  too. The pickers are hidden in this mode. The heading's sort button needs
  `editor` **and** the domain role (`AuthFacade.hasDomainUserRole`), since the temporary tag asks for
  the `user` role. It is left out where no message under the heading has a series of the session domain
  (`GroupedMessageEntry.headingSeriesIds`): the backend refuses to move another domain's message.
- **From the action menu** — interactive mode, with an area picker (one area at a time) and a status
  toggle over `PUBLISHED` / `VERIFIED` / `DRAFT`, seeded from the active list filter.

Closing the dialog refreshes the list either way.

## How a message is rendered

One renderer (`MessageDetailsRenderer`) has a wide blast radius: inside this area it serves the details
row (used by both the Details and Selected views), the details dialog and the comparison dialog; outside
it, the editor's live preview, edit form, status page, template-selection drawer and template-search
popover, plus the sysadmin category template result dialog. A rendering change lands in all of them.
`showPromulgation` is the opt-in those callers use; `foreignLanguage`, which the details dialog, the
live preview and the Status page set, draws a language's dimmed flag after the title. The dialog reads
it from the one description the lookup served; the other two hold every language and ask
`MessageDescriptionService.getForeignLanguage` which one the title falls back to. Its order is: above-attachments →
ID badge → title → References → Parts → Attachments → Charts → Publication → Promulgation (opt-in) →
below-attachments → Source.

- **ID badge** is colour-coded by status. For `NM` messages it appends `(T)` for a temporary notice and
  `(P)` for a preliminary one; `NW` messages never get a suffix. With no short id (a draft) the badge
  renders the translated type plus the main type, e.g. "Permanent NM" — never the title, which sits
  right next to it and would collapse the ID column into the title column.
- **Areas** render as a path built by climbing the parent chain, keeping the two broadest levels. The
  `-999999` sentinel renders as "General". The renderer body deliberately carries no message-level areas
  or dates row: areas live in the heading row and the table column, dates live per message part.
- **References** render the referenced id plus a translated suffix for `REPETITION`,
  `REPETITION_NEW_TIME`, `CANCELLATION` and `UPDATE`; plain `REFERENCE` gets none. Clicking one emits
  the id rather than navigating, so the surrounding surface decides whether to drill. The reference of a
  cancellation warning holds a UID: its `shortId` is what is shown, and `messageId` is what is emitted.
- **Attachments** carry a `display` placement: `ABOVE` renders inline above the body, `BELOW` inline
  below, and everything also appears in the collapsible thumbnail list (collapsed by default). A
  content type starting with `video` renders a `<video>`, everything else an `<img>`. Repository paths
  from the backend are **already URL-encoded and must be concatenated verbatim** — re-encoding
  double-encodes the percent signs and destroys the separators (`MessageUrlBuilderService`).
- **Source** line appends the publish date for messages in a public status, and appends it explicitly
  when the active label does not already interpolate it.
- **Promulgation** renders only for entries whose `promulgate` flag is set, and the heading is gated on
  the same predicate so a message with all channels off shows no orphaned heading. Channel renderers are
  a deployment extension point — see [../country-deployments.md](../country-deployments.md).
- Backend-authored HTML goes through the shared sanitiser (`safe-message-html.pipe.ts`, on
  `MessageHtmlSanitizer` in `shared-html/`), which keeps the elements, attributes and link schemes of
  the product's own list and, of the inline declarations, `text-align` and a capped `padding-left`;
  a text it cannot read is shown as its words. Never call `bypassSecurityTrustHtml` in a component.
- A message part's text that is wider than its box scrolls sideways in it. The box is then a tab stop,
  named after the kind of part, so that the arrow keys can scroll it (`ScrollRegion` in
  `shared-html/`, the public site's too); a text that fits adds no stop, and neither does a grid
  card's cut-off excerpt. Enter and Space in the box do not open the row it is in.
- A row whose follow-up date has passed gets the `.row-attention` red left rail plus a hover title
  (`RowAttentionDirective`) in the table and details views — no row wash, the date text itself is
  deliberately not recoloured, and selection outranks the rail. In the selected view every row is
  selected, so only the hover title shows there. Grid cards carry no such cue.

## Hold-E edit shortcut

`MessageEditShortcutService` tracks whether the plain **E** key is held — ignoring presses inside
inputs, textareas, selects and contenteditable, and ignoring modifier combos — and releases on window
blur so the shortcut cannot get stuck armed. While held, activating a message in the table, grid,
details or selected view routes straight to `/editor/edit/<id>` instead of opening the details dialog.
It is gated exactly like the menu's Edit: the `user` role in the session domain plus a domain-editable
series. A non-editable message just opens normally.

**Known limitation:** on Windows precision trackpads, palm rejection suppresses taps while a key is
auto-repeating, so hold-E plus a trackpad tap does not register. A mouse click works. This is platform
behaviour, not a defect; no fix is planned. `editKeyHeld` is exposed as a signal if a tap-to-arm sticky
mode is ever wanted.

## Deliberate limits

- Selection is never persisted — a reload empties it.
- "Select all" means loaded, not the whole result set. UI wording must not imply otherwise.
- The drill stack is never in the URL; a shared link addresses one message.
- The details drawer's content language is never in the URL and never persisted; a shared link opens in
  the reader's own application language.
- The map view's displayed order is the API's order, not the sort field.
- The date-column type is a per-browser preference, not part of a shared link.
- `aton` round-trips but has no UI.
- Server data is never cached beyond the view showing it; there is no client-side message cache.

## Tests

`ui-apps/admin/e2e/messages-shell.spec.ts`, `messages-flows.spec.ts`, `messages-pickers.spec.ts`,
`messages-row-links.spec.ts` and `messages-map-view.spec.ts` cover the shell, the action flows, the
picker fields, the row-link/new-tab behaviour and the map view. Unit specs sit beside their subjects —
`messages-filter-params.serializer.spec.ts` is the guard on the URL contract above. See
[../testing.md](../testing.md).
