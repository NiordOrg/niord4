Data, not code. Loaded only into a fresh deployment (bootstrap), only by a sysadmin's import (releases), or
only into the demo database (sample). A running deployment's data may differ from these files and is the
truth; nothing here ever changes it.

# Release 2026-12-31: messages without an area have their own heading in a printed list

A list sorted by area, in ascending order, puts the messages without an area last. A printed list and a generated publication wrote the
heading "General Messages" only when no area's heading had been written before it, so these messages stood under
the heading of the last area, which they do not have, and the contents list did not name them. They now stand under
"General Messages", as they do in the administration app's list, and the contents list has a line for that heading.
This folder carries the corrected templates. Three paths changed since the release
`2026-11-23-report-words-as-texts`; every other template is as it was.

| File | Import | What |
|---|---|---|
| `script-resources.json` | Script resources page, Import: a preview, then the import of the ticked paths | the base product's templates and scripts at this release; the three that changed are listed below |
| `texts.json` | Dictionaries page, Import | the base product's English texts at this release. This change adds and changes none: the heading is the text `msg.area.general` of the `message` dictionary, which the templates printed before too |
| `missing-paths.sql` | none: run it read-only, `psql -d <database> -f missing-paths.sql` | the missing-path report as SQL, for the release notes |

## The changed paths, and what changes on paper

| Path | What the fix does |
|---|---|
| `templates/messages/message-support.ftl` | The macro `renderMessageList` writes the general heading above the messages without an area wherever they come in the list, and `renderTOCEntries` writes its line in the contents list. The message list (the standard, draft and public reports), the weekly report, the almanac, the accumulated report and the firing areas' list print their messages with the first; the message list's table of contents is made by the second. The annex and the mail ask for no headings, and print as before. |
| `templates/messages/nm-report-pdf.ftl` | The contents list on the weekly report's first page, which this template writes itself, has the line for the general messages. |
| `templates/messages/nm-tp-report-pdf.ftl` | The list of temporary and preliminary notices, which this template writes itself, has the general heading, in the same style as the areas' headings beside it. |

A list whose messages all have an area, one with no areas at all, and one that is not sorted by area print the same
headings as before; only the general heading of the temporary and preliminary list takes the look of that list's
area headings. The weekly report writes its contents list for a list that is not sorted by area too, as before, and
that contents list now names the general messages wherever they come between the areas.

## How a running deployment takes the changes

Import `script-resources.json` on the Script resources page. In the preview, compare the deployment's stored copies
of the three paths above with this folder's. If the deployment never edited one, tick its overwrite. If it did, carry
the change into its own copy instead, by editing the template on the Script resources page: an overwrite replaces the
stored copy whole, and the deployment's own differences are lost. Tick no other overwrite. The templates need nothing
new of the backend. A deployment that has not imported `2026-11-23-report-words-as-texts` yet reads that folder's
README first; this folder repeats its changes.

A language variant of one of these templates (`x_<ll>.ftl` beside `x.ftl` on the Script resources page) is what a
print in that language reads, and the import does not touch it: carry the change into it by hand.

Prints and issues already made keep what they printed until they are made again.

## The country deployments

Never apply this import on a country's deployment to a path that country's own bootstrap shadows: it would replace
the country's template with the base product's. On 2026-12-31 neither country repository's `be/bootstrap/templates/`
held one of the three paths or a language variant of one, so a country's deployment takes the import as any
deployment does, after comparing its stored copies as above.

Whether to import at all is the sysadmin's decision. Nothing applies these files on its own. A fresh deployment
needs none of this: the bootstrap brings the corrected templates.

The three generated files are written by `ReleaseFilesGenerator` (run by `ReleaseFilesCurrentTest`); this folder
never changes once it is merged into main.
