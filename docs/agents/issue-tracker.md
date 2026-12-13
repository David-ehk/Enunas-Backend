# Issue tracker: the Obsidian vault

Issues live as Markdown notes in the user's Obsidian vault, not on GitHub:

`C:\Users\david\OneDrive\Dokumente\Obsidian\Business\Enunas AI Operating System\12_ISSUES\`

The vault's `12_ISSUES/Issues.md`, section "How it works", is the source of
truth for the format and the resolve steps. Read it before writing. In short:

## Conventions

- **One note per issue**: `ISS-NNNN Short title.md`. The next number is the
  highest `ISS-` number in `12_ISSUES/` **and** `12_ISSUES/Resolved/`, plus one.
- **Front matter**: `type: issue`, `status: active`, `owner: user`,
  `confidentiality: internal`, `entity_id: ISS-NNNN`, `priority`, `updated`.
  Copy the shape of a recent note.
- **Body**: `Back to [[Issues]].`, then the problem, where it is in the code
  (file paths), and what would solve it. Write it so the user can follow it,
  without code jargon where plain words work.
- **Create**: write the note, add a row to the `## Open` table in `Issues.md`.
- **Update**: edit the note; set `updated` to today.
- **Resolve** (fix done and verified): set `status: completed`, add
  `## How it was solved` (what, when, where in the code), move the note to
  `12_ISSUES/Resolved/`, change its `Back to [[Issues]]` to
  `Back to [[Resolved Issues]]`, remove its row from `Issues.md`, add it with
  the date to `Resolved/Resolved Issues.md`, and append a `resolve` entry to
  `Wiki/log.md` (format in `Wiki/CLAUDE.md`). If it still needs a deploy or a
  user decision, leave it open and write the current state into the note.

Never touch the vault's `Raw/` folder.

## When a skill says "publish to the issue tracker"

Create a vault issue as above. Labels such as `ready-for-agent` become a line
`Ready for an agent.` at the top of the body.

## When a skill says "fetch the relevant ticket"

Read `12_ISSUES/ISS-NNNN *.md` (or the `Resolved/` copy).

## Pull requests as a triage surface

**PRs as a request surface: no.**
