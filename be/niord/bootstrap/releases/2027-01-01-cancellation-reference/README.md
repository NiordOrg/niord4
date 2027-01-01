Data, not code. Loaded only into a fresh deployment (bootstrap), only by a sysadmin's import (releases), or
only into the demo database (sample). A running deployment's data may differ from these files and is the
truth; nothing here ever changes it.

# Release 2027-01-01: a cancelling reference prints the short ID of the message it cancels

The reference of a cancellation warning holds the internal ID of the warning it cancels, which no other message has,
so that a link leads to that one warning. The backend now gives the templates the warning's short ID beside it, and
the two templates that print a reference print the short ID. Where there is none, they print the ID the reference
holds, as before. This folder carries the two templates. Two paths changed since the release
`2026-12-31-general-messages-heading`; every other template is as it was.

| File | Import | What |
|---|---|---|
| `script-resources.json` | Script resources page, Import: a preview, then the import of the ticked paths | the base product's templates and scripts at this release; the two that changed are listed below |
| `texts.json` | Dictionaries page, Import | the base product's English texts at this release. This change adds and changes none |
| `missing-paths.sql` | none: run it read-only, `psql -d <database> -f missing-paths.sql` | the missing-path report as SQL, for the release notes |

## The changed paths, and what changes on paper

| Path | What the change does |
|---|---|
| `templates/messages/message-support.ftl` | The macro `renderMessage`, which prints a message in the message list, the weekly report, the almanac, the accumulated report, the firing areas' list, the annex and the mails that hold whole messages, prints `ref.shortId` for a reference, else `ref.messageId`. The link behind it, where a print has one, still leads to `ref.messageId`. |
| `templates/tmpl/navtex.ftl` | The line "Cancel message …" at the end of a NAVTEX text names the message the same way. |

## How a running deployment takes the changes

Import `script-resources.json` on the Script resources page. In the preview, compare the deployment's stored copies
of the two paths above with this folder's. If the deployment never edited one, tick its overwrite. If it did, carry
the change into its own copy instead, by editing the template on the Script resources page: an overwrite replaces the
stored copy whole, and the deployment's own differences are lost. Tick no other overwrite. The templates need the
backend of this release; with an older one they print what they printed before. A deployment that does not take them
prints the internal ID for the reference of a cancellation warning. A deployment that has not imported
`2026-12-31-general-messages-heading` yet reads that folder's README first; this folder repeats its changes.

A language variant of one of these templates (`x_<ll>.ftl` beside `x.ftl` on the Script resources page) is what a
print in that language reads, and the import does not touch it: carry the change into it by hand.

Prints and issues already made keep what they printed until they are made again.

## The country deployments

Never apply this import on a country's deployment to a path that country's own bootstrap shadows: it would replace
the country's template with the base product's. Where a country's bootstrap holds one of the two paths, or a language
variant of one, the country carries the change into its own file.

Whether to import at all is the sysadmin's decision. Nothing applies these files on its own. A fresh deployment
needs none of this: the bootstrap brings the changed templates.

The three generated files are written by `ReleaseFilesGenerator` (run by `ReleaseFilesCurrentTest`); this folder
never changes once it is merged into main.
