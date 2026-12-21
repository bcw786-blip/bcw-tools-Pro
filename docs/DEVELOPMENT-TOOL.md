# Submit your development + hosted BCW Coding Tool (held)

Built 2026-12-21 into the held combined update. Not live until
the Owner sends the combined update to testers and later makes
it public himself.

## How it opens

- Right: **Submit your development** (`submitDevelopment`),
  default OFF for every team admin. Only the Owner can give or
  take it; a holder cannot pass it on.
- BCW Admin dashboard → **Submit your development** →
  **Open coding tool from hosting**. The tool page is served
  from BCW hosting at `/dev-tool`; it is not bundled in the app.
- The server issues a one-time opening code (5 minutes, single
  use, stored hashed, sent in the URL fragment). The page
  exchanges it for a 2-hour tool session that works only for
  the workspace APIs. It is not an admin session and cannot
  call any other admin API. Every request re-checks the admin
  is active and still holds the right.

## Workspace

- Each admin's projects/files are private to that admin,
  including from the Owner. Unsubmitted work is visible to
  nobody else.
- Limits: 20 projects, 100 files per project, 512 KB per
  file, 5 MB workspace. Code/text files only; paths cannot
  escape (`..` refused).
- Editor: accessible plain-text editor, autosave, find/replace,
  go to line, word wrap, text size, JS/JSON syntax check.
- Run preview and tests execute only in a sandboxed frame on
  the developer's own device (opaque origin, no BCW account,
  token, data or settings reachable). Internet calls from the
  sandbox go from that device. Console and errors are reported
  in an aria-live list. Nothing runs on BCW's server.
- Templates: web app, JavaScript feature + test, blank.

## Submit to Owner

- There is no download/export for the developer, in the tool
  or of a submitted package. Honest limit: someone who can
  read code on their own screen can copy it by hand or
  photograph it; the design prevents one-tap export and all
  access to other people's work, member data and secrets.
- Submit to Owner (or uploading files in BCW Admin) creates a
  quarantined submission: submitter, description, declared
  access, files with SHA-256, and a static security scan
  (permissions, network destinations, data access, dynamic or
  hidden code, executables, archive inventory, declared-vs-
  found mismatch). A static scan flags danger; it cannot prove
  a package clean and is not a full antivirus.
- Only the Owner downloads the submitted package (Admin panel,
  attachment + no-sniff, logged) to hand to Muse for checking.
- Approve = **accepted for review only**. Nothing submitted
  runs in the live app or on the server and approval never
  publishes. After checking, the feature is adapted to BCW's
  structure (rights, extra controls, feature control) and
  built in by hand only when the Owner says so.
- Reject/delete, owner alerts and activity-log entries cover
  submission, download, decision, deletion and tool opening.

## Free-hosting truth

The tool reuses BCW's existing free hosting; no new service or
bill. The page is one self-contained file with no external
libraries. Each save/open is one small request. Free limits
(checked 2026-12-21): 100,000 requests/day for the whole
account, 10 ms CPU per request, database 5M rows read and
100,000 rows written per day, 5 GB total storage (500 MB per
database). A few developers coding normally stay far inside
this; the same daily request pool is shared with the whole
app, so heavy autosave by many developers at once would eat
into it. Arbitrary code is never executed on the server, so
there is no server-side code-execution risk or cost; the
sandbox runs on the developer's device.
