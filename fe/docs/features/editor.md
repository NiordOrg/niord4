# Editor

The Editor area (`/editor`) is where a navigational warning (NW) or notice to mariners (NM) is
created, edited, moved through its lifecycle, commented on and inspected. It is one routed shell
with four view-mode tabs (Edit / Status / Comments / History) plus a full-page template-execution
workspace, all sharing a single in-memory working copy of the message.

Code lives in `ui-apps/admin/src/app/features/editor/`. The geometry/positions editor it embeds is shared
(`ui-apps/admin/src/app/shared/components/geometry-editor/`) because the admin Areas and Charts editors use the
same component.

---

## Routes and entry paths

All children hang off one shell route (`editor.routes.ts`) whose `providers` supply `EditorFacade`,
`EditorCommentsStore`, `EditorFieldsService`, `MessageStatusService` and the tag-action services, so
the shell and every child share one state instance.

| Route                             | Purpose                                                   |
| --------------------------------- | --------------------------------------------------------- |
| `/editor`                         | Start screen: create cards + recently-edited drafts       |
| `/editor/edit/:id`                | Open an existing message (pristine)                       |
| `/editor/copy/:id`                | Plain copy into a new draft                               |
| `/editor/copy/:id/:referenceType` | Copy carrying a reference relation to the original        |
| `/editor/edit`                    | Create from a transient seed (blank or a template result) |
| `/editor/execute-template`        | Template-execution workspace                              |
| `/editor/status/:id`              | Status page                                               |
| `/editor/comments/:id`            | Comment thread                                            |
| `/editor/history/:id`             | Revision history                                          |

There are five ways a working copy comes into existence:

1. **Open** an existing message by id — starts clean, Save disabled.
2. **Copy** an existing message, optionally with a reference relation.
3. **Create blank** — the Start screen seeds `{ id: '', mainType }` and enters `/editor/edit`.
4. **Create from a template** — the template-execution result is seeded and enters `/editor/edit`.
5. **Re-run a template** on an open message — the execution view applies the result back.

Paths 2-5 are _born dirty_: the loaded content is not what the database holds, so the message reads
_Unsaved changes_ and can be saved immediately without touching a field. Path 5 counts too, though
the message keeps its `created`: the template's text is only in the browser until saved.

`mainType` (NW vs NM) is chosen only at creation and is never rendered as an editable field. Which
main types may be created is gated per domain (`DomainFacade.supportsMainType`) and on the `editor`
role (`EditorFacade.canCreate`).

### Guards

| Guard                    | Where                                       | What it does                                                                                                                                                                                                                                                                                                                                                                                                                    |
| ------------------------ | ------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `editorExitGuard`        | the shell route                             | Confirms before leaving the editor entirely — the shell teardown drops the working copy. Tab switches never deactivate the parent, so it cannot fire inside the editor.                                                                                                                                                                                                                                                         |
| `unsavedChangesGuard`    | every child route except `execute-template` | Confirms when the _next_ URL would **replace** the working copy: an edit-family route (`/editor/edit*`, `/editor/copy*`), or the Status, Comments or History tab of another message, such as the browser's Back from a copy to the original's Status tab. Confirms too when it is the Start screen while the message is not stored. Every tab of the same stored message passes silently (the load dedupes onto the live copy). |
| `templateSeedGuard`      | `/editor/edit`                              | Redirects to the Start screen when the transient seed store is empty (a reload or deep link) instead of surfacing a dead error panel. Back from the execution page to a new draft it was opened from (on the bare `/editor/edit`) re-seeds the store from the working copy instead.                                                                                                                                             |
| `templateExecutionGuard` | `/editor/execute-template`                  | Keys on the execution view's _own_ local dirtiness — the shared working copy is deliberately untouched until Execute — and applies the same Start-screen rule and the same replacing rule as `unsavedChangesGuard`: Back to a copy draft (`/editor/copy/:id`) or to a tab of another message asks while the working copy has unsaved changes.                                                                                   |

Both unsaved-changes guards key on `hasUnsavedChanges`, not on the dirty latch. Opening a copy, a
template's result or a new message and leaving it unsaved asks before it is dropped; reverting an
edit on a stored message does not ask. Programmatic navigations (save → reload, Clear, cancel →
create-cancellation, template hand-off) are allow-listed **one hop at a time** through
`EditorFacade.bypassGuardOnce()`; `applyLoaded` drops any bypass a guard-less source route never
consumed, so it can never leak into a later genuine prompt. A `beforeunload` handler on the shell
covers tab close. A half-typed comment counts as unsaved for `editorExitGuard`, `unsavedChangesGuard`
and `beforeunload` (see [Comments](#comments)).

A file that is still uploading ends with the edit form, so the same guards look at
`EditorFacade.uploading` (see [Attachments and thumbnail](#attachments-and-thumbnail)). A move that
keeps the message (another tab, Start with a stored message) waits until the upload has ended and then
goes on; a move that replaces the message or leaves the editor asks first, with a text about the upload,
also when nothing else is unsaved. `beforeunload` holds the page as well. The look-up of a message ID typed
in the References field is registered the same way and holds the same moves; while only that runs, the
question is about the message ID (`EditorFacade.uploadLeaveQuestion`).

While the only thing unsaved is a save of the open message that is still running
(`EditorFacade.onlySaveRunning`: nothing typed since it was sent, no upload, no half-typed comment), the
question of the guards and of Clear says that the message is still being saved
(`editor.header.saveLeaveConfirm`), because the save goes on after _Yes_. The save may end while the
question is open. The header then starts no navigation of its own, which would end the one that waits for
the answer: _Yes_ goes where the user was going, and only after _No_ does the address become that of the
stored message (`EditorViewHeader.showStoredAddress`).

Going to the Start screen (the browser's Back included) with edits on a stored message passes
silently: opening the same message again dedupes onto the working copy, edits intact. A message the
database does not hold (no `created`: a copy, a new message, a template's result) cannot be reached
again from Start, so the guard of the page being left asks first, and on _Yes_ drops the working
state (`resetWorkingState`), so neither the shell's leave guard nor a later Forward asks again for
work that is gone. A message whose save ended while the question was open is stored by then, and is kept. The rule is one helper (`confirmStartWithUnstoredMessage`), used by
`unsavedChangesGuard` and by `templateExecutionGuard`: Back from a new message made by Execute
lands on the execution page, which finds its seed used and goes to Start, and that move asks too
(one prompt, which also covers the page's own typed parameters).

`templateSeedGuard` finds the template store empty on every return to `/editor/edit` through the
history, because the edit form used the seed up. When the page being left is the execution page and
the working copy is a message the database does not hold (the new draft on the bare `/editor/edit`
that "Run template…" was opened on), it re-seeds the store from the working copy, as the execution
page's own Cancel does, so Back returns to the draft. From any other page it redirects to Start; when the working copy is unstored
it is dropped first, since that page's guard has already asked about replacing it, so the redirect
does not ask a second time. A reload, or a Forward after a discard, finds the facade empty and goes
to Start.

"Run template…" is offered on a copy too (`/editor/copy/:id`), and that route has no seed: going
back to it loads a fresh copy over the working copy. So Back from the execution page to a copy
draft is a replacement, and `templateExecutionGuard` applies `unsavedChangesGuard`'s replacing rule
(one helper, `replacesWorkingCopy`): while the working copy has unsaved changes, the move asks first
(one prompt, which also covers the page's own typed parameters), and _No_ keeps the copy with what
was typed into it. The same holds after Execute on a copy: Back to the execution page, _No_ at its
move to Start, then Back once more to the copy route asks before the executed message is replaced.
Going back to the Edit tab of the same stored message passes, as on every editor page.

The router runs with `canceledNavigationResolution: 'computed'` (`app.config.ts`): when a guard's
_No_ cancels the browser's Back or Forward, the history moves back to the entry the user was on, so
the page they came from stays in the history and a second Back or Forward still works. This holds
for every guarded route of the application, not only the editor's.

---

## Who may edit, who may only read

- The shell route admits `EDITOR_VIEW_ROLES` (`user`, `editor`, `admin`, `sysadmin`). A plain `user`
  may open, read and comment — every mutation is gated separately.
- The nav item is deliberately stricter than the route — a plain `user` reaches the area only by
  deep link or a message-row link; see [shell and auth](./shell-and-auth.md) → _Areas and who may
  enter them_ before widening either.
- A message is **editable** while `DRAFT` or `VERIFIED`, or always for an `admin` (admins may edit
  `PUBLISHED` and `CANCELLED` messages) — except a message Niord made by itself (`kind` present and
  not `WARNING`, `isSystemMessage`), which nobody edits: the backend refuses its save. A cancellation
  warning shows a read-only banner above every tab and offers no Copy; its status actions stay, so
  it can be cancelled. The banner says to cancel it only while it is `PUBLISHED`.
- `EditorFacade.editableNow() = editable() && isEditor()` is the single "may mutate now" gate. Every
  form-control `disabled` rule, every part control and the Save button key off it, so they cannot
  diverge; the facade's structural mutators refuse when it is false, so a broken UI cannot write
  either.

---

## The working copy

`EditorFacade` (route-scoped, not root) owns one `message` signal plus its lifecycle invariants.

### The flags

| Flag            | Meaning                                                                                                                                                                                                                                                             |
| --------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `dirty`         | One-way latch, born `true` on copy/create/template, cleared only by a load or a save. No control reads it any more.                                                                                                                                                 |
| `userTouched`   | Set only by a genuine user edit — never by a programmatic load.                                                                                                                                                                                                     |
| `changed`       | The working copy's canonical content signature differs from the immutable loaded baseline. Programmatic writes the user did not make (adjust copy-back, per-language desc padding, `''`/`undefined` normalisation, part re-indexing) compare equal and never count. |
| `_unstoredLoad` | Private: the loaded content is not stored. `applyLoaded` sets it from its `dirty` option (paths 2-5); an ordinary load, `reload`, the post-save reload and `resetWorkingState` clear it.                                                                            |

`hasUnsavedChanges = (userTouched && changed) || _unstoredLoad` drives the header's save-status
chip, the Save button, the Clear and Reload confirms, both discard guards, `beforeunload`, the
template page's replace confirm before _Execute_ and the status buttons. Reverting an edit on a
stored message clears it; on a message never saved (or a template's result not yet saved) it stays
until a save or a reload. The sticky `dirty` latch does not clear on a revert.

### Race guards

Two monotonic counters protect the working copy:

- `loadToken` is bumped before every async load/copy/create/reload; a response applies only if its
  token is still latest, so navigating to a sibling message mid-fetch cannot clobber the newer one.
  A load of something else also drops the held message at once: the page shows the progress bar, not
  the old message under the new address, and going back to the old one reads it again, which makes the
  first load's answer stale. The one message that stays is an unstored one going back into the editor
  from the template page (`createMessage` with a template of the same id): it is in no database, so it
  is held, with the form locked, until its successor is there. A return to the held message does
  **not** bump the counter, unless a load is still on its way: every switch of tab is such a return,
  and a save or status change on its way would be taken for one of a message left since.
- `adjustSeq` is bumped on every fired adjust **and** every load, so a superseded or racing adjust
  response is dropped. A load also cancels any pending debounced adjust. `save()` waits for the adjusts
  first (see [Saving](#saving)).

`save()` bumps neither: it remembers `loadToken` as it was and reports `open: false`, leaving the working
copy alone, when the editor went on to another message while the save ran (`watchShown`, which compares
the message's id as well as the token). The header then tells that
the message was saved, naming it, and stays where it is.

`loadExisting` of a message whose own save still runs waits for that save's answer before it reads
(`runningSaves`, by message id). A read made earlier could bring the message as it was before the save, and
the next save would overwrite the first without a word. A save that fails ends the wait too. The header's
Reload is disabled while a save runs, for the same reason.

`loadSeq` is a separate public counter bumped on every genuine load; the edit view repopulates its
form on that alone, never on the per-field patches it makes itself (which would loop).

### Trap: the route injector outlives the visit

Angular scopes a route's `providers` to the route **config**, not the activation, so `EditorFacade`
is _not_ recreated when the user leaves and re-enters the editor. `EditorShell.ngOnDestroy` calls
`resetWorkingState()`; without it a discarded draft would resurface through the same-id load dedupe.
Downstream session state (field expand/opt-ins) resets by keying on the cleared baseline.

### Errors

A failed load sets `loadStatus = 'error'` and every view (edit, Status, Comments, History) renders an
inline panel with the facade's `loadErrorPanel` text. Retry, which replays the last load action, shows
only while `canRetryLoad` holds; otherwise the panel offers _Back to the start screen_
(`leaveToStart()`, which drops the working state first). A `403` on a load or a copy means the message
is outside the session domain, or the user may not open it, and Retry can never fix it: the editor
drops the working state, stays on the address and says so ("not in the current domain, or you may not
open it; choose its domain in the header"; a copy says it cannot be copied in the current domain). A
domain switch reloads the application at the same address, so choosing the message's domain in the
header then opens it; the same reload is why a switch away from an open message shows this panel too
(the editor cannot tell it from a followed link). The 403 does not name the message's domain, so no
one-click switch is offered. A load with nothing to replay (no template, a refused create) shows no
Retry either. Mutation failures toast — see [coding standards](../coding-standards.md).

---

## The edit form

### One Signal Forms value model

`EditForm` holds a **single** Signal Forms value model carrying only the message's scalar and
per-language value fields: type, series id, number, short id, the three dates, the boolean flags,
`horizontalDatum`, and `Record<lang, string>` slices for titles, vicinities and sources (N
languages, from the configured language list — never a hardcoded two).

Everything structural — references, parts, geometry, areas/categories/charts membership,
attachments, promulgations, publication text, field opt-ins — is deliberately **not** mirrored
there. Each flows through a cohesive `EditorFacade` mutator, so there is never a second write path
for the same state.

The bridge is one guarded sync point in both directions:

- **facade → form** repopulates only when `loadSeq` bumps.
- **form → facade** runs on a serialized-snapshot diff: a genuine edit marks touched, patches the
  message, and derives the adjust cadence from the prev/next diff. No per-field `valueChange`
  handler writes the same slice twice.
- A third narrow effect mirrors an out-of-band `message.type`/series change (the promulgation
  auto-deduce) back into the model, re-seeding the guard first so it does not re-patch or re-adjust.

Editability is one schema `disabled` rule per control, all keyed on `editableNow()`; the two
date rules narrow that baseline further (below).

### Field visibility

The editable-message payload carries `editorFields`, a `fieldId → shown` map the backend recomputes
from the message's area, category and series (over the deployment's `editorFieldsBase` setting) on
every load **and** every adjust. The frontend consumes it read-only.

`EditorFieldsService` unions that map with a static field universe that supplies opt-in candidates
for keys the map omits and pins the order of the "Manage optional fields" menu
(`components/manage-optional-fields/`):

- `showField(id) = map says shown || the user opted in this session`. Opt-ins are session state keyed on
  the loaded message's id: they last over a save and a reload and go when the message is left. Opting in
  does not flip the backend map.
- Always-shown core rows (`type`, `id`, `title`, `areas`, `categories`, `publish_date`) are never
  opt-in-able and are excluded from that menu even when the map carries them present-but-false.
- `note` is excluded too: NOTE is a message-**part type** chosen from the part-type switcher, not a
  standalone row, so an opt-in would reveal nothing.
- References, Charts, Attachments, Publication, Source and Layout are _sticky-visible_: they render whenever
  the message already carries references, charts, files, a publication text or a source in some language, or a
  layout setting (`separatePage`, `thumbnailPath`), whatever the map says. All but References and Charts look at
  the loaded baseline as well, so that the row does not vanish while its last file is removed, its text
  cleared or its box unticked.
- The map spells the event-dates gate `time`; call sites spell it `event_dates`. Both spellings are
  accepted everywhere and collapse to one canonical key.
- Four fields are **part-indexed** (`event_dates`, `positions`, `subject`, `description`): their
  expand/edited-state arrays hold one boolean per part and are spliced in lock-step with part add /
  remove / move.

There are six part types, each button of the part-type switcher gated separately, and each per-part
row gated on the part's type as well as on the map:

| Part type                              | Switcher gate |
| -------------------------------------- | ------------- |
| `DETAILS`, `TIME`, `POSITIONS`, `NOTE` | `part_types`  |
| `PROHIBITION`                          | `prohibition` |
| `SIGNALS`                              | `signals`     |

- A part already **of** a type always shows that type's button, so an existing type stays visible
  and changeable whatever the map says.
- When the backend omits the `part_types` key **entirely** the four-type group renders anyway — the
  switcher is never unreachable.
- Event dates need a `DETAILS` or `TIME` part (or intervals already on the part); positions need
  `DETAILS`, `POSITIONS` or `SIGNALS` (or geometry already on the part); the subject line is
  `DETAILS`-only; the description body renders on every part.

A fixed field list anywhere in the edit form is a bug. Per-deployment differences in which fields
appear ride entirely on `editorFields`, never on a frontend branch.

### Identifiers and series

- The series dropdown offers the session domain's series, narrowed to the message's `mainType`.
- A message type is offered when **any** matching series permits it; a series with an empty or
  absent `types` list permits all types. Picking a type when exactly one series permits it
  auto-selects that series.
- Number vs short-id editability are mutually exclusive and series-driven:
  `numberSequenceType === 'MANUAL'` **with** a short format makes the **number** hand-editable;
  `MANUAL` **without** one makes the **short id** hand-editable. Otherwise a read-only id badge is
  shown, and the whole short-id row is hidden when the sequence type is `NONE`.
- `rehydrateMessageSeries` replaces a pruned series with the full domain object on load. A series
  belonging to **another** domain is preserved untouched so an unrelated field edit cannot wipe it
  from the save payload.

### Dates

`publishDateFrom` is editable only while `DRAFT`/`VERIFIED`; `publishDateTo` and the follow-up date
stay editable through `PUBLISHED`. These rules **narrow** the `editableNow()` gate and never widen
it. Event-date intervals live on the part: an all-day interval is snapped to the whole-day bounds of
the **domain's** zone, and duplicating an interval with a day offset shifts the wall clock in that
zone (DST-safe). With no session domain there is no zone, and the editor refuses rather than
resolving a day in the browser's zone. See "Dates and time zones" in
[coding standards](../coding-standards.md).

Closed, the Dates row shows the publish range and, when the message has a follow-up date, a badge
after it: a flag, the label, the date and the calendar days to it ("in 43 days", "tomorrow",
"today", "3 days ago").

- The days are counted from today to the follow-up day, both days read in the **domain's** zone
  (`calendarDaysBetweenInZone`), and worded by `Intl.RelativeTimeFormat` in the active locale, so
  the count needs no text in any language pack. With no session zone the count is left out; the
  date stays. The count is taken when the row renders and is not kept running.
- The count's words therefore come from the browser's own language data, not from a language
  pack, and a pack cannot change them. For a UI language that data covers thinly the browser falls
  back by itself and may mix languages in one badge: Node's data words "today" and "tomorrow" in
  English beside numbered forms in another language for one such language. The base product ships
  English only; a country whose build has such a UI language checks the count in the browsers its
  editors use.
- The row is empty only when the message has neither publish dates nor a follow-up date. With a
  follow-up date alone the viewer itself says "No publish dates", in the look of the row's empty
  text, ahead of the badge: the row's own empty text would replace the viewer and hide the badge.
- A follow-up date that has passed, by the rule the message list marks a row with
  (`MessageDateFormatterService.isOverdue`, so from 00:00 of the day itself), gives the badge
  `.is-attention`, the hue of the list's attention rail. The day count says the same in words, so
  colour is not the only cue. With no session zone there is no day count, and the badge is still
  marked, because whether the date has passed needs no zone: its hover title ("Follow-up date has
  passed") is then the one cue besides the colour, as it is on a row of the list.
- The row's edited dot covers the follow-up date as well as the publish dates, and the badge is
  what makes a changed follow-up date visible while the row is closed.
- `followUpDate` is epoch milliseconds as loaded and an ISO string once the form has written it
  back, whatever the model's type says; the badge reads both.

### Languages in the rows

A closed row shows its text in the interface language and falls back to the message's first language
(`MessageDescService.descForLangOrDefault`). A language that has a title but no source or vicinity
is common, so Source and Areas fall back to the first language that has that text
(`textForLangOrDefault`). An area or a category that was just picked holds the one language it was
searched in, so after a switch the picker (`TreeEntityField`) reads its name from the search-by-id
endpoint, for its own labels and for the closed row, which asks the picker (`namesOf`). The message
keeps what the picker gave it.

### The adjust round-trip

`POST /messages/adjust-editable-message` re-derives server-owned values. It is the only thing that
refreshes the auto-generated title, the short id and the field-visibility map while editing.

| Trigger                                | Cadence                              |
| -------------------------------------- | ------------------------------------ |
| Type selected                          | immediate, `inclPromulgations: true` |
| Series selected                        | immediate                            |
| Areas or categories changed            | immediate                            |
| A template's result taken over         | immediate                            |
| Part add / remove / move / type change | immediate                            |
| Number, vicinity, subject keystrokes   | debounced 500 ms, flushed on blur    |

A category decides which optional fields are shown (`editorFields`), and a template's result carries
its category but the field map of the message before it, so both ask. An adjust that supersedes one
still on its way with `inclPromulgations` takes that option over, or a type's channels would be lost
with the dropped answer.

It must **not** fire on: part body/details edits, charts, geometry, references, attachments, promulgation field edits, or publication text. Routing those through mutators that
never adjust is what keeps the cadence structural rather than a convention.

The merge (`applyAdjustment`) is selective, never a blind replace: titles are copied per language
only while `autoTitle` is on and only for languages already on the working copy; the short id
follows only when the number drives it; promulgations only when requested; `editorFields` always
follows. A failed adjust is logged, not toasted — nothing is lost, because the working copy is only
touched on a fresh response — and the next save asks for it again.

### Message parts

A message always has at least one part; removing the last one re-adds an empty part. Parts are
positional — the UI addresses them by array index while the wire field is `indexNo` — and are
re-indexed on every add, remove and move. Every structural commit also re-threads the message-wide
`startCoordIndex` across all parts (see [Geometry](#geometry-and-positions)). The Parts panel head
owns the Add affordance; each card carries a drag grip plus move-up/move-down/remove. Every one of
those operations pairs the facade mutator with the `EditorFieldsService` splice so per-part row
state follows its part.

The seeded first part carries `hideSubject: true` — as the only part, its subject would repeat the
title composed from that same subject — while a part added later leaves the flag unset, because with
two or more parts the subject is what tells them apart. It is a **default at creation, never a
correction**: nothing re-derives it afterwards, so a user who unticks it keeps that choice through
every later save.

### Live preview

The right-hand pane renders the working copy through the shared message-details renderer, with the
status stepper on top. Above 1080 px it is an inline splitter pane with a draggable (and
keyboard-resizable) width; at or below 1080 px it flips to a header-triggered drawer. Clicking a
region of the preview expands the matching edit-form row, scrolls it into view and focuses its head
— resolved from an explicit `data-pv-field` marker where present, otherwise from the nearest known
renderer child component.

---

## Saving

- Dispatch is `POST` (create) when `message.created` is false and `PUT` (update) when true — never on
  the presence of an id. A copy or template result carries an id but is not `created`.
- The first save is the safety-critical moment: the backend assigns the permanent id and moves the
  temporary edit repository folder to its permanent location, so the editor re-resolves the saved id
  to pick up the new `revision` and `editRepoPath` before anything else touches repository files.
- **An answer that is lost.** The server may have stored a new message whose first save, or the read after
  it, got no answer. The working copy then has no `created`, and the next `POST` is refused with a 409 (the id is
  in use). `EditorFacade` remembers the ids it sent a first save for; for one of those it reads the message and
  sends the working copy as a `PUT`, with its own `editRepoPath` and `revision`: its uploaded files are there,
  and the backend counts the revision itself. A 409 at the first save of an id is another message's: it stays a
  refusal, and the id is forgotten, so that a later save does not overwrite that message.
- **Save waits for the adjusts.** The short id of a hand-numbered message, and the promulgations of a newly
  chosen type, are made by the adjust round-trip and stored as sent. So `save()` fires a debounced adjust at
  once, asks again for one that failed, and sends the message when the answer is merged. When the editor went
  on meanwhile, the answer is merged into the message as it was left. When the adjust fails, the message is
  saved as it is, and the header says so (`SavedMessage.adjusted`, `editor.save.notAdjusted`).
- Pre-save validation is synchronous: main type + type required, series required, and the publish
  interval rejected only when **both** endpoints are set and `from > to` (a from-only interval is
  valid).
- Saving a `VERIFIED` message resets it to `DRAFT` server-side; the header confirms before saving.
- After a save from an edit-family route the editor navigates to the canonical `/editor/edit/:id`
  (the first save of a copy mints the real id), unless another navigation is on its way (see
  [Guards](#guards)). Saving from the Status / Comments / History tabs
  stays put.
- While a save is in flight the edit form's pane is `inert` and `aria-busy`: the save sends the
  message as it stood at the click, adjusted, and then repopulates the form from the server's copy, so an edit
  made in the round trip would be overwritten without a word. The same lock (`EditForm.locked`) holds
  during a status change of the open message and during a reload, whose answers repopulate the form
  too. The header and the preview stay live;
  a field that had focus loses it for the round trip.
- **A channel without a text is not stored.** The backend keeps only a promulgation that holds something to
  send, so a channel ticked without a text comes back unticked. `save()` compares what it sent with what
  came back and reports `channelsWithoutText`; the header names them in a second notice
  (`editor.save.channelsWithoutText`).
- **A save that fails because the session has ended** (a 401, or a token that could not be renewed, which
  is no HTTP answer: `EditorFacade.sessionEnded`) gets a notice of its own that stays until it is closed.
  The page is a guest's from then on and offers no Save, also after a login in another tab, and a login in
  the page itself loads it anew. So the notice says to copy the changes over in another tab.
- **Save waits for an upload.** A save gives the message a new edit folder, and a file that arrives in
  the old one is lost, or makes the backend refuse every later save. Pressed while a file uploads, Save
  validates and asks as always, then waits (`EditorFacade.uploadsEnded`), validates again and sends the
  message as it stands then; the form stays open meanwhile. A failed upload has its own toast and does
  not hold the rest back. Nothing is saved when the message was left or reloaded during the wait. Clear
  and Reload ask first while a file uploads.
- Save lives on the shared editor header, not on the edit form, because the save gate spans the
  whole editor: unsaved edits survive tab switches, so the user must be able to save from any tab.
- `created` ("saved at least once") also gates the Status / Comments / History tabs, the Reload
  button, Print and the tag actions. The Edit tab is always present.

Concurrent edits are **last-write-wins**: the message REST API offers no locking or optimistic
concurrency, so two editors saving the same message overwrite each other.

---

## Status workflow

`MessageStatusService` owns the state machine. Every transition is double-enforced — the button is
rendered only for the right status _and_ the service re-checks before firing — and reloads the
canonical message on success. When the editor went on to another message while the change ran, the
answer is only told (`EditorFacade.watchShown`, the rule `save()` uses): no reload, no copy page, and a
409 uses the text that does not speak of a reload. `MessageNoticeService` puts the message's ID, or its
title while it has none, in front of such a notice (`editor.aboutMessage`), for a save as well.

```
DRAFT ──▶ VERIFIED ──▶ PUBLISHED ──▶ CANCELLED
  │   ◀── (un-verify)
  └──┬── DELETED ──┘ (from DRAFT or VERIFIED)
```

- **Verify and Publish share one validation gate** (`canPublish`): a type, a message series, an ID
  where the series is numbered by hand (or the number its ID is made from), at least one non-empty
  title in some language, and every `MANDATORY`-requirement promulgation set to promulgate. The
  failure toast lists exactly what is missing; of a channel that lacks its text too it says so
  (`promulgationsWithoutText`), since ticking it alone would not survive the save.
- **Verify and Publish name every ticked channel without a text**, mandatory or not, in the same confirms
  and with the save's own line (`editor.save.channelsWithoutText`); nothing is refused for it. The actions
  wait for the save, which unticks such a channel, so `EditorFacade.channelsWithoutText` keeps what
  the saves of the open message left out, through later saves and the reload after a status change. A name
  goes when the message comes back with the channel stored, or without the channel; all go when another
  message is opened or the editor is left. It adds a channel that is stored ticked with nothing to send.
  NAVTEX with a transmitter ticked and SafetyNET with an area are stored and not named.
- **A navigational warning without an area** is verified and published like any other, but a public site
  that lists by region does not list it. The confirms of both actions, on the Status page and above the live
  preview, warn about it (`isWarningWithoutArea`, `editor.status.noAreaWarning`); nothing is refused. The
  confirm of the bulk dialog of the messages area names such warnings by the same rule.
- **Un-verify** (`VERIFIED → DRAFT`) is exposed only by the preview stepper's clickable Draft node;
  the Status panel has no such button.
- **Cascade-cancel:** publishing offers to also cancel the `PUBLISHED` messages this one references
  with `CANCELLATION`, `REPETITION`, `REPETITION_NEW_TIME` or `UPDATE`. The set comes from a
  dedicated server query, not from walking the message's own reference list; on confirm the client
  sends a single `cancelReferencedMessages` flag and the backend performs the cancellations. The
  publish and the cancellations are one transaction: a referenced message the current domain cannot
  change answers 409 before anything changes, and a failed cancellation rolls the publish back.
- **A refused change** toasts the backend's reason, which `refusalReason` (`shared/api/`) reads off
  any 4xx but a 401 for every status change, here and in the bulk dialog. A reason the publish gate
  sends with a code (`refusals`: no title, a mandatory channel off, an ID taken or missing) is shown in
  the page's language with the bulk dialog's texts (`util/status-refusal.util.ts`). A 409 (e.g. a transition
  another officer's change made invalid, or one made in another tab) also reloads the message, so the
  panel shows its status as it is now (`editor.status.error.refusedReloaded`); any other refusal
  (`editor.status.error.refused`) keeps the message as it is. Any other failure keeps the action's
  own toast and the message as it is.
- **One status change at a time:** while a change is on its way to the backend, of the open message or
  of one left since, every status action is disabled on the Status page and above the live preview
  (`MessageStatusService.busy`). A change confirmed then, in a dialog that was open before, is not sent
  and a toast says so, so a second confirm cannot send a change again and the first change's notice
  cannot pass for the success of another.
- **Scheduled publishing:** a `VERIFIED` message carrying `publishDateFrom` shows no Publish button
  at all — the panel prints the scheduled date instead and the backend scheduler releases it. Any
  new publish affordance must respect that split, or a scheduled message gets published twice.
- **Cancel** applies to `PUBLISHED` only and optionally re-enters the copy flow to draft a
  cancellation message — offered for NM messages only.
- **Copy** is the one action with no status precondition; it is gated on `isEditor` alone.
- Every status action is disabled while the editor has unsaved changes (`hasUnsavedChanges`): save
  or discard first. An edit changed back enables them again; a message never saved keeps them
  disabled until its first save. They are disabled while a file uploads too, because the reload after a
  change gives the message a new edit folder.
- The Status page also carries the rendered message with its own **content-language** switcher
  (independent of the UI language) and the publication-membership panel.

The stepper above the live preview maps the status onto `Draft → Verified → Published` and appends a
fourth `Expired`/`Cancelled` node once the message reaches a terminal post-publish state; a
`DELETED` message renders no flow. It carries only the forward action plus the un-verify step-back
— Delete, Cancel and Copy live on the Status page.

---

## Copy, cancel and reference flows

A copy may carry one of five relations to the original: `CANCELLATION`, `REPETITION`,
`REPETITION_NEW_TIME`, `UPDATE`, `REFERENCE`. Anything else on the route degrades to a plain copy.
The copy dialog picks between `/editor/copy/:id` and `/editor/copy/:id/REFERENCE` — the plain
`REFERENCE` is what the "include a reference to the copied message" checkbox sends (offered for NM
only), and the backend adds it to the new draft's references. `CANCELLATION` rides the
cancel → create-cancellation re-entry.

References themselves are structural rows on the working copy: add, delete, drag-reorder, retype,
autocomplete a target, and a per-language description. All of them mutate immutably through facade
methods and none of them adjust.

A `CANCELLATION` reference that holds the UID of a public message arrives with that message's `shortId`:
the box shows it (`MessageIdField.valueLabel`) while `messageId` stays the UID. `setReferenceField` drops
it when the row gets another message, and the backend ignores one that is sent.

A reference's target is always the whole id of a message the search found: picked, or typed in full in
any letter case and stored as the message spells it. A part of an id is never written to the working
copy, whose row then has a blank `messageId`, which the backend drops at a save; the box keeps the
typed text and says so once it is left. The search orders its short-id matches by length, the newest
first among equally long ones, so a whole id is among the answers however many longer ones contain it.

Such a text is kept by `EditorFacade`, beside the message and never in it (`referenceRows`: each
reference with a key of its own and its typed text), so nothing that is sent carries it. It follows its
row when that is moved or removed, outlives the Edit tab, and goes when another message, a reload or a
save replaces the references. The template page gives the same message back, unstored: after its Cancel
or Execute a reference that has the same place and content as before keeps its text, and one that a
template wrote or changed has none. Back on the Edit tab the box shows it again and looks it up again, unless
the search has told that no message has the ID.

Until the search has answered, a typed whole id is not in the working copy. The look-up starts at once
when the box is left, and the field registers it with `EditorFacade.trackUploads`, so Save, a change of
tab and the status buttons wait for it as for an upload; the header's chip names files only. Save, on any
tab, asks again for a text whose look-up failed (`EditorFacade.lookUpAgain`, which asks itself, as the
field may not be on the page), and when it fails again it saves nothing and names the text
(`editor.field.references.lookUpFailed`). A save drops a row whose text the search knows no message for:
`save()` reports such texts as `referencesLeftOut`, and the header names them once the message is saved
(`editor.field.references.leftOut`), not when the save fails, as the row is still there then.

A reference's ID opens the message it points to in the details dialog the editor shell hosts, on the
Status tab, in the read-only Edit tab, in the live preview and in the example message of the template
drawer and the template popover (which closes first). In the live preview the rest of the
references region opens the References row, as the other regions open theirs.

---

## Rich content, attachments and insert dialogs

### Description and publication text

The per-part **description** body is a `full`-preset rich-text editor per configured model language,
mounted only while the row is expanded. The message-level **External** (`publication`) and
**Internal** (`internalPublication`) bodies use the `inline` preset, which emits no root `<p>` and
preserves the server-owned `publication=<id>` span attribute untouched through load → unrelated
edit → save. A publication span otherwise keeps only `title`, `lang`, `dir` and a `class` narrowed
to the message-HTML vocabulary; every other attribute on it is dropped. Both bodies live in the
message's per-language `descs` and are written through a dedicated facade mutator that rebuilds the
descs immutably, seeds a language that has no entry yet, and never adjusts. Rendered message HTML is
sanitised — the collapsed description row included; the toolbar's table/cell class vocabulary is a
contract with the global stylesheet and the shared class vocabulary — see
[UI standards](../ui-standards.md). Every preset
narrows the `class` of a table, row, cell and link to that vocabulary where it parses content, and
gives a link with a `target` `rel="noopener noreferrer"`, as the sanitiser does.

The `full` and `basic` presets keep the two inline declarations the sanitiser renders: a stored
`padding-left` on a paragraph, heading, list, list item or table cell, and a stored `text-align` on
a table cell, validated and capped with the sanitiser's own rules. An indented block of dates
therefore shows indented on the editing surface as in the preview, and survives an edit elsewhere in
the body. The toolbar creates neither; the alignment buttons act on paragraphs and headings, so
aligning one paragraph in a cell overrides the cell's stored alignment for that paragraph only.

### Insert dialogs

| Dialog              | Behaviour                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| ------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Insert time         | Entirely client-side. A part picker appears only for a multi-part message; the chosen part's event-date intervals render as a checkbox list, previewed through the shared interval phrasing in the **target body language**, joined with `<br>`. An empty selection previews the "until further notice" phrase. The "include time zone" toggle persists in `localStorage`.                                                                                                                                                                                                                            |
| Insert locations    | Lists the chosen part's geometry features **excluding** buffered ones (features carrying parent ids), with a map picker alongside the checkbox list, and posts the selection to the backend's geometry formatter with a template (numbered list / bullet list / table / from-to table / text) and a coordinate format (`dec`, `dec-2`, `dec-1`, `sec`, `navtex`). Preferences persist in `localStorage`; a stored template value of `list` is rewritten to `numbered-list` on read. Insert is disabled while the preview is blank: loading, failed, or a from-to table of an odd number of positions. |
| Insert publications | Edit mode when the caret sits inside a `publication=<id>` span (prefilled by id), else insert. The chosen publication's own format decides whether a `parameters` field appears (its template carries a `${parameters}` placeholder); a `link` field appears for a LINK-type publication. Both actions post `update-message-publications` (omitting `lang` updates every language) and the server-rendered per-language HTML is upserted into the working copy — never regenerated client-side.                                                                                                       |
| Image picker        | Lists the message's own **image** attachments only (`type` starting `image/`) — the only shape that renders as an inline `<img>` — and inserts the repository file URL.                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Link                | Plain link insert/edit over the current selection.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| Add sources         | Offers `active` sources only (the catalogue endpoint returns all with a flag, so the filter is client-side). Each selection may carry a date, resolved and printed in the **session domain's** zone; with no domain, Add refuses. The composed text is produced per configured language, joined with that language's `term.and`; a source with neither an abbreviation nor a name in a language is written as the default language has it, else as the first language that does, and is left out only when no language has either.                                                                    |

### Attachments and thumbnail

File surfaces are facade-driven, not form controls.

- Uploads go to the message's attachment repository path, one request per file. The shared uploader
  sends them one at a time in pick order (also across picks made in a row), so files picked together
  are appended in that order; the backend keeps the list order it is sent, and the public site and
  the PDF show it. A failed upload toasts the backend's reason. A file of 50 MB or more is refused by
  the proxy in front of the backend, with an HTML page and no reason, or by the backend itself where no
  proxy does, with Spring's fixed sentence that leaves the limit out. Both have a text of their own
  that names the limit (`shared.fileUpload.tooLarge`); it follows the two settings by hand.
- Both fields tell the facade while an upload of theirs runs (`EditorFacade.trackUploads`), a snapshot on
  its way included. Save, a change of tab, the status buttons and "Run template…" wait for it, and the
  header's chip says that a file uploads. A new surface that uploads into the edit folder must register
  the same way.
- Every load gives the message a new edit folder, so each uploader belongs to one folder: opening another
  message, or loading this one again, ends its upload and drops the files still waiting. An answer for a
  former folder is not added (`addAttachments`, `setThumbnail`). A row whose upload runs stays on the
  page until it has ended, also when the field is taken away meanwhile.
- The attachments table reorders by a grip on each row: dragged (CDK drag-drop on the `<tbody>`), or
  moved one place by the up and down arrow keys on the grip, which keeps the focus. Both go through
  `moveAttachment(from, to)`, which refuses out-of-range and no-op moves and marks touched.
- Removing an attachment always drops it from the model, but deletes the **physical** repository file
  only when its path lies under `editRepoPath/revision/` — the current unsaved revision. A file from
  an earlier saved revision is a model-only removal, so revision history stays intact. The thumbnail
  follows the same rule.
- Attachment display is `''` (none) / `ABOVE` / `BELOW` / `SEPARATE_PAGE`; width and height are
  CSS-unit strings such as `50%` or `200px`, not numbers. Choosing "none" deletes display, width and
  height together so a hidden attachment carries no orphaned dimensions.
- The thumbnail comes from either a file upload or a map-snapshot capture dialog; both answer with
  the new repository path, which is then set on the message.

---

## Promulgation channels

A message carries one promulgation entry per channel configured for its domain. The entry set is
**server-computed** and replaced wholesale whenever adjust runs with promulgations included — so a
type change discards unsaved per-channel edits.

- Each promulgation type has a requirement of `MANDATORY`, `OPTIONAL` or `DEFAULT`. The asymmetry is
  enforced in the facade as well as the checkbox: a `MANDATORY` channel that is already promulgating
  can be switched **on** but never off. A `MANDATORY` channel left off blocks verify and publish.
- Enabling a channel while `message.type` is still unset auto-deduces the type when the promulgation
  type maps to exactly one message type — routed through the _same_ type-select cadence, so there is
  one adjust path, not two.
- **Generate** posts the whole message and merges the single returned promulgation back into the
  matching entry **by `typeId`**: present fields overwrite recursively, arrays wholesale, absent
  fields survive, the serialization discriminator and `type.typeId` always survive, and sibling
  channels keep their unsaved edits. Generate-all regenerates every enabled channel. Both ask first
  only when there is a text to replace (Generate-all once for all of them).
- An answer without a text (the message has none in the channel's language) leaves the text that is
  there, and a notice says so (`editor.promulgation.generateNoText`). Which field is the text is known
  for the base product's services only (`util/promulgation-text.util.ts`); a service a country adds is
  always asked about and gets no such notice.
- Endpoint roots differ by operation and are easy to get wrong: generate and the type lookup sit
  under the **plural** `/promulgations/…` root (`/promulgations/generate/{typeId}`,
  `/promulgations/promulgation-type/{typeId}`), while reformat sits under the **singular** root with
  a doubled service segment (`PUT /promulgation/{serviceId}/reformat-{serviceId}`). Both live in
  `features/messages/services/api/promulgations-api.service.ts`.

Per-channel editors are a **dependency-injection registry**, not a switch: `PROMULGATION_EDITORS` is
a multi-provider token keyed by `serviceId`, and an outlet dispatches on
`promulgation.type.serviceId`. An unknown id renders nothing. Each editor receives a
`PromulgationEditorContext` (patch / generate / reformat / busy / message status) as an input, so it
never reaches for the facade itself.

| Channel   | Editor specifics                                                                                                                                                                                                                |
| --------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| NAVTEX    | Read-only preamble, a checkbox per configured transmitter, a monospace body with a 40-column guide, priority `NONE`/`ROUTINE`/`IMPORTANT`/`VITAL`, and a Format action that replaces only the body text.                        |
| SafetyNET | A radio list of the type's areas (with a warning when promulgating with none), a monospace body, priority limited to `SAFETY`/`URGENCY`, and a SafetyNET id field that is not rendered at all until the message is `PUBLISHED`. |
| Twitter   | A single tweet field capped at 140 characters; no Format action.                                                                                                                                                                |
| Audio     | Free-text body plus Generate.                                                                                                                                                                                                   |

Core registers all four editors in `features/editor/promulgation/core-editors.providers.ts`, and
their viewers in `features/messages/promulgation/core-renderers.providers.ts`. A country adds the
editor and viewer of a service of its own through `provideCountry()` in its `country.providers.ts`,
which in the base product (`country-specific/default/country.providers.ts`) registers nothing.
There is no country conditional anywhere in core. See
[country deployments](../country-deployments.md).

---

## Geometry and positions

Geometry lives on each message **part**. The editor is `<app-geometry-editor>` in
`ui-apps/admin/src/app/shared/components/geometry-editor/`, opened in a near-full-window modal from the positions
row (and lazily loaded, so the buffer maths stays out of the initial bundle).

The open positions row shows a read-only mini-map above the coordinate table. It draws on
`<app-base-map-layers>` with the checkbox layer switcher at its bottom left, as the other
administration maps do, so whether it starts on the sea chart follows the deployment's
`wmsLayerEnabledByDefault` and it is OpenStreetMap alone where no WMS is shown. Its box starts at
`h-72` and resizes vertically by the browser's own grip (`resize-y`, between `min-h-40` and
`max-h-[80vh]`); the map follows through its ResizeObserver, and the height is not remembered. The
edit-as-text dialog's preview map draws on the same base layers, without a switcher.

### The shared editor

It is a **value editor, not a form**: `[geometry]` (a GeoJSON `FeatureCollection` in EPSG:4326) goes
in, `(geometryChange)` comes out on **commit only**. Escape or Cancel discards the working set; OK
with no actual edit closes like Cancel rather than manufacturing a change on the host. Working state
is one signal of OpenLayers features that the map interactions, the coordinate tree, the import
dialogs and the buffer/ops actions all build on, with its own undo/redo history. It provides its own
`MapShellService` so the layer switcher — lifted out of the map into the collapsible left overlay —
shares the same shell and layer registry.

`editType` parameterises it for three surfaces:

| Value      | Used by                                                | Effect                                                                                      |
| ---------- | ------------------------------------------------------ | ------------------------------------------------------------------------------------------- |
| `message`  | the editor's part card and the template execution card | Per-feature property panel (names per language, restriction), affected-area buffers, Import |
| `features` | admin Areas and Charts extent editors                  | A plain multi-feature collection; no property panel, no affected areas                      |
| `feature`  | —                                                      | Reserved; suppresses the edit-as-text action                                                |

The order of the features is the order in which the message numbers its positions, so only a drag of
a card may change it. The map layer's `VectorSource` is therefore built on an OpenLayers
`Collection`: with its spatial index alone, `getFeatures()` lists the features by where they lie and
puts a moved one last. A new feature goes last; the result of a merge, split or convert takes the
place of its original (of the first selected one for a merge).

Draw modes come from the `drawControls` CSV, default
`point,polyline,polygon,select,remove,measure` (`box` is opt-in). Geometry operations offered are
**merge, split and convert** only (convert targets `LineString`, `Polygon`, `MultiPoint`); set
operations (subtract / intersect / union) are deliberately not offered.

### Coordinate naming and indexing

Per-coordinate names are feature properties keyed `name:<coordIndex>:<lang>`, where `coordIndex` is
a breadth-first index over the feature's serialized coordinates that **matches the on-map label
index**. Per-feature names use `name:<lang>`. Any operation that changes coordinate order (merge,
split, convert, vertex insert/delete in the tree or on the map) must offset those indices, or labels
silently attach to the wrong points; folder nodes in the tree carry the
`[coordIndex, coordIndex + count)` span they cover, including a polygon ring's skipped closing vertex.
OpenLayers' `Modify` does not say which vertex it inserted or deleted, so the editor layer compares
the vertices before and after each single geometry change between `modifystart` and `modifyend`: over
the whole drag a vertex can be both inserted and moved.

At the message level, `startCoordIndex` is re-threaded across all parts on every structural or
geometry commit **and on every load**, delegating each feature's coordinate count to the geometry
serializer so the skip rules for buffered features stay in one place.

Feature ids inside the editor are transient client-side UUIDs, never server identifiers.
Serialization on commit strips only the transient `selected` flag; every other property survives.
Geometry equality tolerates a small coordinate epsilon, because the editor round-trips through
EPSG:3857 and back and that perturbs coordinates far below the smallest real edit.

### Affected areas (buffers)

An affected area is a **derived** feature identified solely by carrying `parentFeatureIds` (a CSV of
its parents' transient ids), alongside `restriction`, `bufferType`, `bufferRadius` and
`bufferRadiusType`. It is recomputed whenever a parent moves or the radius changes, is locked in the
feature tree (read-only card, no checkbox, no drag handle), and is offered only in `message` mode.

| Action              | Requires                                  |
| ------------------- | ----------------------------------------- |
| Add affected radius | ≥ 1 selected feature of any geometry type |
| Add affected path   | ≥ 2 selected **point** features           |
| Add affected area   | ≥ 3 selected **point** features           |

Rules a maintainer must not "fix":

- Radius maths is hybrid **by design**: an all-point selection produces exact geodesic circles; any
  other selection is offset with a planar-buffer library after an EPSG round-trip. There is no
  `1/cos(latitude)` correction anywhere — both paths are already latitude-correct.
- A path or area buffer also accepts a positive radius, giving a corridor or an expanded ring, so the
  radius control is shown for **any** buffer feature.
- A zero, blank or non-numeric radius yields the bare merged parent geometry — never an error, never
  a deletion. A degenerate buffer result falls back the same way.
- A buffer is cascade-deleted **only** when none of its parents survive. Losing some parents keeps it
  alive and it rebuilds as its declared type once the values are valid again.
- `bufferType` must round-trip through the saved GeoJSON even though it is not displayed, or a path
  or area buffer cannot be recomputed after the message is reopened.
- The buffer property keys and `isBufferFeature` live in their own module, separate from the buffer
  maths, so a read-only consumer (the preview layer) can recognise an affected feature without
  pulling the geometry library into its bundle. Keep that split.

Affected areas are computed client-side and persisted inside the part's GeoJSON by the ordinary
message save; there is no buffer endpoint. Map views render the stored polygon as-is and never
re-buffer.

### Import and text

The import dialog has three tabs: **From Area** (an area that carries a geometry — supplied through
the `AREA_GEOMETRY_SOURCE` token so the shared component does not depend on a feature service),
**From Text** and **From UTM**, the latter two parsed by the backend. Drag-and-drop accepts GeoJSON,
KML and WKT; a dropped feature carrying an `mrgid` property is special-cased because such exports
order coordinate pairs lat,lon. "Edit as text" prefills from the backend's geometry formatter, and shows the backend's reason when it
refuses the text (a line or a text that is too long).
Apart from those three parse/format endpoints and the injected area source, the editing surface makes
no HTTP calls.

### Compute from locations

Three geometry-driven derivations, all disabled unless the message is editable and at least one part
defines geometry, and each mutating only in its success callback so a failure toasts and leaves the
working copy intact:

| Action              | Sends                                                                                                                                         | Adjusts after |
| ------------------- | --------------------------------------------------------------------------------------------------------------------------------------------- | ------------- |
| Compute areas       | the geometry **excluding** `affected`-restriction features                                                                                    | yes           |
| Compute charts      | all features                                                                                                                                  | no            |
| Copy area locations | fetches the selected areas with geometry in every language and flattens their descs into `name:<lang>` feature properties onto the first part | no            |

GeoJSON `properties: null` must be normalised to `{}` before it reaches the backend.

The backend refuses a save (400) whose geometry has too many positions or holes, is nested too deep or
has a feature property named `geometry`. Unchanged stored geometry is left alone, but a stored message
over a limit cannot grow. The header shows the reason a 400 gives (`editor.save.refused`). The numbers
are in the backend's `MessageShapeLimits` and in the GeoJSON model guide.

### The sandbox

`/dev/geo-editor` hosts the geometry editor standalone and is registered only when
`environment.production` is false: in the development and local builds, never in a production or a
test build. It is the editor's regression harness — the
spec that drives it documents what is deliberately left manual (vertex modify, shift-delete,
box-select, translate and file drop all need canvas-pixel precision).

---

## Template execution

### Templates are categories

A "template" is a **category** whose `type === 'TEMPLATE'`. The metadata lives on the category:
`scriptResourcePaths` (the server-side scripts), `stdTemplateFields` (which standard message fields
its execution form exposes), `templateParams` (its own parameters) and `messageId` (a linked example
message). A category is executable only when it is a `TEMPLATE` **and** carries script resources.
Authoring happens in the Sysadmin area — see [sysadmin](./sysadmin.md).

Execution is gated by the session domain's `templates` capability and by the `editor` role; the
catalogue search is always domain-scoped, so only the active domain's templates are offered. A
template's linked example message id may be a UUID or a short id.

Parameter types come from the backend catalogue and are polymorphic: `STANDARD` (identified by name
— text, number, boolean, date, light character, call sign, AtoN name), `LIST` (a values array whose
selected **value object** is stored, not a key) and `COMPOSITE` (nested parameters, one level). The
catalogue is fetched **without** a language filter on purpose, so a LIST value keeps every language's
descriptions and re-localizes per body language at execute time. Light-character and call-sign
inputs validate server-side while typing and commit the backend-normalised value.

### Entry points and the two transient stores

- **Start screen → "from a template"** opens an anchored template-search popover; picking one seeds
  the execution store with a placeholder (`blank`: only the main type and the template) and enters
  the execution view directly, which swaps the placeholder for a fresh server blank of that type.
- **Categories row → "Run template…"** in an open message seeds a clone of the working message and
  the current URL as the return target. The execution view keeps that clone as it is, saved or not
  (a new message or a copy), unsaved changes included.

Two root-provided stores carry state in opposite directions and are deliberately separate, so the
shared execute route has no consume-ordering coupling:

- `TemplateExecutionSeedStore` carries the seed **into** the execution view, plus the return URL.
- `TemplateMessageStore` carries the finished result **out**, into the `/editor/edit` route.

A third, `TemplateValuesStore`, holds the value records of the **last** Execute and the id of the
message they made. A message does not carry its parameter values and the server does not keep them,
so this is the only way "Run template…" can open with them. When the view opens, a position gets back
only the values typed for the same place, never by its number, and a line says so when the message has
a description and some values are not known (`valuesNotKept`). The values are kept before the result is
saved, so the store also keeps the words the result had: a message opened with other words (the result
was discarded, a colleague changed it, or the text was corrected by hand) still gets the values, with
a line that says they did not write this text (`otherText`).

The editor lays a result from `TemplateMessageStore` over a fresh server blank but keeps the result's
own id: a never-saved message or copy has a repository path, and attachment and image paths, made
from that id, and the create request refuses an attachment outside the folder of the id it sends.
Only the Start screen's blank seed, whose id is empty, takes the server blank's id.

### The execution view

A full page under the editor shell, not a dialog. Left column: a Templates card (chosen templates as
chips, with Change and reorder), a Base fields card, and one parameter card per selected template.
Right column: the live preview, which flips to a drawer at the same 1080 px breakpoint as the edit
form. Template selection is a right **drawer** (category filter, searchable checklist, and an example
panel rendering the hovered template's linked example message), reopenable via Change; it opens
automatically when nothing is chosen. A ticked template stays chosen while a search or a category
hides it. There is deliberately no numbered-step breadcrumb.

The execution form renders **exactly** the standard fields and parameters the selected templates
declare — no more, no less. A standard field shows when **any** selected template declares it.

**Load-bearing invariant:** `templates[]`, `values[]` (one parameter record per template) and the
working copy's leading `parts[]` are three parallel, index-aligned arrays. Every add, remove and
reorder — from the drawer, the chips or the card controls — must update all three atomically. Each
template owns one `DETAILS` part, created with an empty geometry collection and an event-date array
when the message has too few.

Positions inside a template card behave exactly like the editor's: a read-only mini-map (the same
base layers and switcher, and the same vertical resize from a starting height of `h-64`) plus the
full geometry editor in `message` mode, committing on OK. A geometry feature counts as a template
**position** only when it has no `parentFeatureIds` and its restriction is not `affected`. A
parameter flagged `positionList` renders once per derived position; everything else renders once per
template. Editing a part's geometry derives the message's areas from it — but only when no area is
picked yet and never applying an empty answer, so an unattended background call cannot eat a
hand-picked area; the explicit compute button is the override.

### Preview and execute

There is **no preview endpoint**. The live preview calls the same `PUT /templates/execute` as the
final Execute and gets a whole re-rendered message back, debounced 500 ms with supersede-cancellation
and an immediate Refresh control as a fallback. The last good render is kept on error, so a failing
keystroke never blanks the pane. A text or a number counts while it is typed, not only when its field is
left; `NumberEntry` does not write to a number field between the first key and the moment it is left, so
that a half-typed "1.0" or "-" is not rewritten. The working copy is local to the view until Execute, so no preview
round-trip dirties the shared editor state.

The execute payload is `{ ...workingCopy, categories: [...nonTemplateCategories, ...templates] }`
plus one value record per template — non-template categories survive, and the order of the template
categories **is** the execution order. Each value record is
`{ posDecimals, positions, …one entry per paramId }`, where `positions` is derived from the
template's part geometry (one entry per non-buffer, non-`affected` feature, so a `positionList`
parameter can repeat over it). Each derived position carries its geometry in the **nested
coordinates** shape the template scripts iterate, built by `serializeReadableCoordinates` in
`components/template-execution/template-position-rows.util.ts` — never raw GeoJSON; the wire shape is
in [backend API notes](../backend-api-notes.md) → _Templates_. When the positions change on the page, what was typed
for a position follows it by place (`carryPositionValues`, same file): a deleted position takes its values
with it, and a moved one keeps them while the number of positions is the same.

Execute is held back while a `mandatory` parameter is empty (`missingMandatory` in
`template-execution-view.ts`; the header names the labels, and the button's `aria-describedby`
points at that line). Empty is `undefined`, `null`, a blank string or an empty array; a boolean is
never empty. A `positionList` parameter is checked in each derived position record. A COMPOSITE's
children are checked one level down, and only when the composite is itself mandatory or one of its
children has a value; a mandatory composite with no mandatory child needs one child filled. The
preview keeps running, and the backend checks nothing: a direct `PUT /templates/execute` runs with
the parameter empty.

A result that lost the description of a part whose template writes from positions, and had none, is
refused: a notice says so, and neither the message nor the page changes.

Execute is a whole-message replace, never a field merge: the rendered result overwrites the working
message. A saved result is applied straight to the facade and lands back on its own edit URL; a new
or draft result is seeded to the transient store and enters the born-dirty template route. Execute
asks first ("this will replace your message") while the editor has unsaved changes — an edit, or a
copy or new message never saved — and not for a saved message whose edits were undone. Cancel
confirms when the view is dirty and restores the untouched working message.

Date handling is asymmetric and must survive every round-trip: the standard `publish_date` and
`event_dates` fields commit ISO strings, while date-typed template **parameters** commit epoch
milliseconds.

There is zero country-specific behaviour in this UI. A deployment's template bodies are backend
script resources imported as `TEMPLATE` categories per domain; which templates exist and what each
exposes is runtime catalogue data.

---

## Comparison, comments, history

### Comparison dialog

Three tabs — Side-by-side, Changes (a word-level HTML diff) and Data (a JSON snapshot diff) — with
two entry points: the messages list when exactly two messages are selected (both sides prefilled in
selection order) and the editor action menu for a saved message (which seeds the open message).
Each side loads the full all-languages message by id (UUID or short id both accepted), and a language
toggle switches the **content** language of both sides independently of the UI language.

### Comments

`EditorCommentsStore` owns the thread at the **editor route**, not on the comments page, because the
tab badge must show the comment **total** on every tab and the message payload carries only the
unacknowledged count — there is no total in it. Fetching at the shell (the action menu injects the
store, creating it on entry) makes the badge correct before Comments is ever opened. It is
deliberately not on `EditorFacade`, which many specs construct bare.

- The thread is language-tagged, so it refetches on a language change and on every message reload.
  The editable working copy never refetches on a language change — that would discard edits.
- Comments render in the order the server returns them. A comment is editable when it is new, when
  it is the current user's own, or when the user is an `admin`.
- Acknowledge is offered for a saved, not-yet-acknowledged comment; the acknowledging user and date
  are recorded.
- Entering e-mail addresses flips Save to "Save and send" — the endpoint is the same, and the backend
  mails because addresses are present. The address field offers a typeahead over known users.
- Comment bodies are sanitised before rendering.
- A logged-in non-editor can read the thread and create and acknowledge comments.
- The compose draft (the "Add comment" text and recipients) is kept on `EditorCommentsStore` for the
  visit, not in the page: a switch to another tab and back, or a trip to the Start screen and back
  to the same message, finds it again. It is cleared only when the thread itself changes (another
  message, or none) or its own post succeeds — a reply or edit saved from another card must not
  wipe it, a post answered after another message was opened leaves that message's draft, and a failed
  post keeps it. While it holds text or recipients, leaving the editor
  (`editorExitGuard`), a navigation that replaces the working copy (`unsavedChangesGuard`) and a
  reload or tab close (the shell's `beforeunload`) ask first, as for unsaved message edits; the
  shell's teardown drops it. The reply and edit editors of existing comments are not kept.
- A comment is sent once: its button is locked until the answer. For the compose card the lock is on
  `EditorCommentsStore`, per message, so a return to the tab before the answer does not offer the same
  comment again; a comment card locks its own Save and its Edit and Reply. The fields stay open
  meanwhile, and a success empties or closes the editor only if it still holds what was sent, so text
  typed in between is kept. A failed reply or edit stays open with its text.

### History

A revision table (version, timestamp, user — "System" when the change was not made by a person, and
status) beside a recursive JSON-diff pane. At most **two** revisions can be selected; an unselected
row's checkbox disappears once two are chosen. The selection is ordered oldest → newest so the diff
is independent of click order. Selecting exactly one revision lists the attachments captured in that
snapshot; a click on one opens the same preview as on the Status tab. The version numbers come from the
backend, which counts a message's entries 1, 2, 3 from the oldest when it answers; they are not the row
versions stored with the entries, which have gaps. History is not language-tagged and does not refetch on a
language change; it does refetch on a message reload. The snapshot itself is opaque server-produced JSON.

### Publication membership

The Status page also shows which publication series the message appears in, one row per **series**
(an in-force series re-lists a message in every edition, so the row says how many issues), with three
claims: published, withdrawn and pending. See
[publications domain rules](../publications/domain-rules.md).

---

## Deliberate limits

- The live-preview pane width is not persisted; it returns to its default on every open.
- `/editor/execute-template` is not deep-linkable: the seed travels only through the in-memory store,
  and a reload or pasted URL returns to the Start screen.
- The template selection list has no arrow-key roving focus.
- The two insert-dialog preference keys in `localStorage` are unprefixed.
- Concurrency is last-write-wins (above).

---

## Where to look

| Concern                                                                                                                                          | Files                                                                                                                                                                                 |
| ------------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| State spine, all mutators                                                                                                                        | `ui-apps/admin/src/app/features/editor/services/editor-facade.ts`                                                                                                                     |
| Pure rules (adjust merge, part algebra, series rules, publish validation, change signature, promulgation merge, coordinate re-index, repo paths) | `ui-apps/admin/src/app/features/editor/util/`                                                                                                                                         |
| Field visibility and row state                                                                                                                   | `ui-apps/admin/src/app/features/editor/services/editor-fields.service.ts`                                                                                                             |
| Status machine                                                                                                                                   | `ui-apps/admin/src/app/features/editor/services/message-status.service.ts`                                                                                                            |
| Form host                                                                                                                                        | `ui-apps/admin/src/app/features/editor/views/edit-form/`                                                                                                                              |
| Template execution                                                                                                                               | `ui-apps/admin/src/app/features/editor/views/template-execution-view/`, `components/template-execution/`                                                                              |
| Geometry editor                                                                                                                                  | `ui-apps/admin/src/app/shared/components/geometry-editor/`                                                                                                                            |
| Promulgation registry                                                                                                                            | `ui-apps/admin/src/app/features/editor/promulgation/`, `ui-apps/admin/src/app/features/messages/promulgation/`, `ui-apps/admin/src/app/country-specific/default/country.providers.ts` |

End-to-end coverage: `ui-apps/admin/e2e/editor-shell.spec.ts`, `ui-apps/admin/e2e/editor-start.spec.ts`,
`ui-apps/admin/e2e/editor-edit-form.spec.ts`, `ui-apps/admin/e2e/editor-template-execute.spec.ts`,
`ui-apps/admin/e2e/geometry-editor-sandbox.spec.ts`. Conventions in [testing](../testing.md).

Related: [architecture](../architecture.md) for the layer and import rules,
[messages](./messages.md) for the list the editor returns to, [UI standards](../ui-standards.md)
for the shared controls this area composes.
