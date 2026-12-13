# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with
code in this repository.

The Java / Spring Boot backend has its own guide at `backend/CLAUDE.md` — read
that for build commands, tech stack, and module-level architecture. This file
covers repo-wide agent workflow only.

## Agent skills

### Company brain and issue tracker

Two brains, split by kind of knowledge:

- **This repo + Claude's project memory:** how the code works — architecture,
  money model, gotchas, test infrastructure.
- **The Obsidian vault** at `C:\Users\david\OneDrive\Dokumente\Obsidian`:
  what is decided, open or next for Enunas — decisions, legal/tax policies,
  and **all issues** (`Business/Enunas AI Operating System/12_ISSUES/`). Don't
  keep business state (open problems, pending decisions) in project memory;
  put it in the vault.

Issues live in the vault, not on GitHub. See `docs/agents/issue-tracker.md`.
**When work in this session fixes an issue `ISS-xxxx`, update the vault in
the same step, before reporting done** — resolve it if the fix is verified,
or note the new state if it still needs a deploy or a user decision. New
problems found in the code are filed there too. The vault's own rule "code is
read only" applies to sessions started in the vault, not to this one.

### Domain docs

Single-context: one `CONTEXT.md` plus `docs/adr/` at the repo root.
See `docs/agents/domain.md`.

### Payment debugging

Not enabled by default — see `docs/agents/mollie-mcp.md`. The Mollie MCP
(live account-state lookups) has per-session overhead the backend's own SDK
path doesn't need for normal feature work; enable it for the session when you
actually need it, then remove it again.

### Code style

`ponytail` (full intensity, its default) governs every implementer subagent
in step 3 of the feature workflow below, and applies more broadly too — it's
auto-invocable on any coding task, per its own trigger. It governs
**solution shape**: YAGNI first, reuse before writing, stdlib/native before a
dependency, shortest working diff. It does not override TDD's test-first
sequencing (see step 3) — the two operate on different axes: ponytail
decides how much code and which rung of the ladder; TDD decides the order
code and tests get written in. `/ponytail lite|full|ultra` adjusts intensity
for a session; "stop ponytail" reverts to normal mode.

## Feature workflow

Build → review → deepen, with a gate right after intent-gathering so
throwaway work doesn't pay the full price of production work.

### 1. Elicit intent, then classify

`superpowers:brainstorming` — elicit intent/spec (skip if the conversation
already settled it).

Then classify in two words: **production** or **spike**.

- **production** → the full chain below, TDD enforced, all four review layers.
- **spike** → step 2's `writing-plans` only (skip it too if trivial). Skip
  TDD, skip all review layers. If a spike becomes real, it re-enters at step
  3 with tests written for what's being kept. (`test-driven-development`
  already carves out this exception in its own text — "throwaway
  prototypes, generated code, configuration files" — this gate just makes
  it a decision instead of fine print.)

### 2. Stress-test and plan (production only)

- `grilling` (mattpocock) — only for genuinely contested decisions. Don't
  run it reflexively alongside brainstorming on routine work; it does a
  different job (decision-tree stress-test vs. intent-gathering).
- `superpowers:writing-plans` — bite-sized, TDD-baked-in implementation plan.

### 3. Build test-first

`superpowers:subagent-driven-development` executes the plan: a fresh
implementer subagent per task, following `superpowers:test-driven-development`
(red → green) for each, task review via `requesting-code-review` after each
task, broad review at the end.

TDD is *how* this step executes, not a separate later stage.
`superpowers:test-driven-development` is the default entry point — not
mattpocock's `tdd` (same trigger, `disable-model-invocation` added to avoid
the collision; still available via explicit `/tdd` for its seam/anti-pattern
reference and its ties into `codebase-design` vocabulary).

**Every implementer subagent runs under `ponytail`** (see Code style above):
TDD sequences red → green, `ponytail` shapes what "green" looks like — the
shortest, most reused, least-dependency-adding implementation that passes
the test. Include this instruction explicitly in each implementer subagent's
dispatch — a fresh subagent doesn't inherit the session's active skill
state.

This matters most exactly here, not as a general nicety: fresh implementer
subagents are the single biggest token sink in the whole workflow — one per
task, each rebuilding context from scratch since none inherit the session's
history. A bloated implementation compounds that cost twice over: more
tokens to write it, then more tokens for every downstream layer (task
review, `/code-review`, both audits below) to read and reason about. Keeping
`ponytail` mandatory here is the cheapest lever in this file for controlling
total spend — cheaper than any model-tier choice in the table below.

Run `superpowers:verification-before-completion` before claiming any task done.

### 4. Review — four layers, in order

Each layer asks a different question; run them in this order, heaviest last.

**Before layers 3 and 4, run a `ponytail` pass over the diff first.** Both
are Opus-tier (see model table) precisely because they're judgment-heavy and
expensive per token; spending that budget re-discovering YAGNI violations,
unneeded abstractions, or a dependency that a stdlib one-liner would've
covered is the same finding a cheap `ponytail` pass catches for free. Fix
what it flags, *then* run the expensive layer on the smaller remaining diff.

1. **`requesting-code-review`** (superpowers, subagent) — did we build what
   the plan said?
2. **`/code-review`** (built-in, diff-scoped) — correctness bugs,
   reuse/simplification/efficiency cleanups.
3. **`/thermo-nuclear-code-quality-review`** (user-invoked,
   `disable-model-invocation: true` — Claude cannot start it autonomously) —
   strict maintainability: abstraction quality, giant files, spaghetti
   condition growth. Read-only.
4. **`/improve-codebase-architecture`** (user-invoked, same restriction,
   **run after (3), never alongside it**) — scans for deepening
   opportunities, writes an HTML report to the OS temp directory, then runs
   an interactive grilling loop that mutates code, `CONTEXT.md`, and ADRs. It
   weights recently-changed files from `git log`, so running it after the
   feature lands gives it the right hot spots. Calls `codebase-design`,
   `grilling`, and `domain-modeling` (all installed).

**Why this order, and why not three same-tier passes:** layers 1–2 check
against a written artifact (the plan, the diff) — bounded, mechanical.
Layers 3–4 are cross-file judgment calls where a miss is expensive to
recover later — see the model table below for why they're priced
differently, not just ordered differently.

If layer 4 produced a large refactor, re-run layer 3 scoped to that refactor
before shipping.

### 5. Finish

`superpowers:finishing-a-development-branch` — decide how to integrate.

`/to-spec` — file follow-up work as an issue in the vault (see
`docs/agents/issue-tracker.md`). Resolve the vault issues this branch fixed.

## Bug workflow

`superpowers:systematic-debugging` replaces steps 1–2 above as the entry
point, then rejoins at step 3 for the fix.

## Model / cost policy

Model switching is **manual** — no skill or this file can enforce it. Only
skills that dispatch an `Agent` call (`subagent-driven-development`,
`dispatching-parallel-agents`, `requesting-code-review`) take a `model:`
param; everything else runs inline in whatever model the session is
currently on. Enforcement is `/model opus` before phases 1–2, `/model sonnet`
before phase 3 onward, and explicit `model:` overrides on `Agent` dispatches.
No `claude-budget`/`better-model`-style automation exists in this
environment — don't assume one does.

| Phase | Model | Why |
|---|---|---|
| `brainstorming` | Opus | Design decisions, low volume |
| `grilling` | Opus | Only when contested; skipped otherwise |
| `writing-plans` | Opus | Plan quality sets execution quality for everything downstream |
| `subagent-driven-development` — implementer | Sonnet | Mechanical, against an already-good plan |
| `subagent-driven-development` — per-task reviewer | Sonnet | Spec compliance, bounded scope |
| `subagent-driven-development` — boilerplate tasks | Haiku | Explicit `model:` override, only for tasks the plan flags mechanical |
| `requesting-code-review` | Sonnet | Checked against a written artifact |
| `/code-review` (built-in) | Sonnet, effort medium/high | Diff-scoped correctness + cleanup |
| `/thermo-nuclear-code-quality-review` | **Opus** | Cross-file abstraction/design judgment — the layer where a miss is hardest to recover; earns the expensive model |
| `/improve-codebase-architecture` | **Opus** (Sonnet if economizing) | Judgment-heavy but runs rarely, only on branches that touched architecture — cost is bounded by frequency, not by downgrading the model |
| `verification-before-completion` | Sonnet/Haiku | Run commands, check output |
| `finishing-a-development-branch` | Haiku/Sonnet | Mechanical decision tree |
| `/to-spec` | Sonnet | Writes a vault issue |

Two Opus picks in the review stack, not zero and not four: three same-tier
passes miss the same things three ways. The heterogeneous mix (two bounded
layers, two judgment-heavy ones) catches more per token than flattening
everything to one model.

## Context discipline

The biggest token lever isn't model tier or review count — it's not loading
things you're not using:

- Don't glob or survey the whole repo at session start. Start from the task.
- Any MCP server with per-session schema overhead and rare use gets
  **documented, not left enabled** — see `docs/agents/mollie-mcp.md` for the
  current example. Preserve the option through the doc, not the config.
- Review scope stays diff / `git log` hot-spots only, never a full-repo
  sweep — true for both mattpocock review skills and the built-in
  `/code-review`.
- Don't run `brainstorming` and `grilling` by default on the same task —
  escalate to `grilling` only when something's genuinely contested.
- `ponytail` before the expensive stuff: mandatory for every implementer
  subagent (step 3) and run as a pre-pass before layers 3–4 of the review
  (step 4). A cheap lazy-pass catching bloat is strictly less expensive than
  an Opus-tier layer catching the same bloat later.

## Skill dependencies

`/improve-codebase-architecture` calls `codebase-design` (architecture
vocabulary: module, interface, depth, seam, adapter, leverage, locality),
`grilling` (the step-4 decision loop), and `domain-modeling` (keeps
`CONTEXT.md` and ADRs current). All three are installed.

Skills live in `.agents/skills/`, symlinked into `.claude/skills/`. See
`.agents/skills/ATTRIBUTION.md` for upstream licensing and the one recorded
modification (disabling `tdd`'s auto-invocation).
