# Architect / executor handoff — assessment brief

Date: 2026-11-28
Status: **proposal only. Nothing implemented. Not approved.**
Author: OpenCode session (DeepSeek V4.1 Flash), for review by an independent model.
Pilot repo: `E:\Kenny\Huawei` (BYD Open Remote — Android companion + Huawei watch module)

---

## 0. What is being asked of you (the assessor)

You are not being asked to implement this. You are being asked to **break it on paper** and answer the open questions in §6.

Ground rules:

1. **Verify, don't trust.** Every factual claim below is marked with how it was checked. Re-check the ones that matter to you. Cite the doc page when you correct me.
2. **Flag what you cannot verify.** Anything not checkable on this machine or in public docs is a guess; say so rather than filling the gap.
3. **Do not install `agy`, do not edit the repo, do not commit.** This is a reading exercise.
4. Output: a verdict per open question (§6), then — most valuable — *what breaks first* and *the single smallest change that de-risks the most*.

---

## 1. Goal

Two models, one loop, asymmetric cost:

| Role | Model | Why |
|---|---|---|
| Architect — reads the code, writes the spec, writes the plan, audits the result, decides | Antigravity (`agy` CLI, Gemini-class model, high effort) | Judgment. Small share of tokens. |
| Executor — reads files, greps, edits, runs Gradle, iterates on test failures | `opencode-go/deepseek-v4.1-flash` via OpenCode | Volume. ~90% of tokens, ~$0.07/$0.50 per M in/out. |

Target behaviour: on **every project**, the architect thinks and the executor does. The human should not be a message bus between them.

Pilot: the next feature in this repo (`docs/superpowers/specs/2026-11-27-byd-location-journey-design.md`, status: draft).

---

## 2. Verified environment (2026-11-28)

| Fact | How verified |
|---|---|
| OS: Windows, shell `bash` (Git Bash). Repo at `E:\Kenny\Huawei`, branch `main` | `uname`, `git branch --show-current` |
| **Working tree is dirty**: ~20 modified files under `android-companion/`, plus untracked `APK/` | `git status --short` |
| `opencode` CLI **v2.3.0 installed** | `opencode --version` |
| OpenCode desktop GUI is a **separate installed app** (`@opencode-aidesktop`) | `ls %LOCALAPPDATA%/Programs` |
| `opencode-go/deepseek-v4.1-flash` is a valid model id | `opencode models \| grep opencode-go` |
| `opencode run` supports `-m/--model`, `--agent`, `--format json\|default`, `--file`, `--session`, `-c/--continue`, `-w/--worktree`, `--auto`, `--archived` | `opencode run --help` |
| Antigravity **IDE and App installed** (`%LOCALAPPDATA%\Programs\Antigravity IDE`), its `bin\antigravity-ide.cmd` is the VS Code-style launcher only — **no headless agent** | inspected `antigravity-ide.cmd`; it execs `resources\app\out\cli.js` |
| **`agy` (Antigravity CLI) is NOT installed** | `where agy` → not found; no `~/.gemini/antigravity-cli/` |
| Latest `agy` v1.5.16; Windows install `irm https://antigravity.google/cli/install.ps1 \| iex`; binary lands in `%LOCALAPPDATA%\agy\bin` | antigravity.google/download, docs/getting-started |
| `~/.gemini/` contains `antigravity`, `antigravity-backup`, `antigravity-ide`, `config/` — and **no global `AGENTS.md`**, **`config/mcp_config.json` is empty** | `ls ~/.gemini/config`, `cat mcp_config.json` |
| Global OpenCode config `~/.config/opencode/opencode.jsonc`: providers `relace` + `cosmosin`, `superpowers` plugin, two `instructions` files | read |
| Repo already has the artifact convention `docs/superpowers/{specs,plans}` (7 specs, 6 plans) | `ls` |
| Superpowers plugin installed globally (provides `brainstorming`, `writing-plans`, `executing-plans`, …) | `opencode.jsonc` |

### `agy` capabilities that the design depends on (from official docs, not yet exercised here)

- Headless: `agy -p "…"`, `--output-format text|json|stream-json`, `--json-schema`, `--print-timeout`.
- JSON envelope fields: `conversation_id`, `status` (`SUCCESS|ERROR|CANCELED|INTERRUPTED|INVALID|WAITING|RUNNING`), `response`, `error`, `usage`.
- Conversation reuse: `--continue` / `--conversation <id>`; or one long-lived process via `--input-format stream-json` (**requires** `--output-format stream-json`).
- Model/effort pinning: `--model <slug>`, `--effort low|medium|high|xhigh|max`; `agy models` lists slugs; an unknown slug **exits non-zero** in headless mode.
- Permissions: `permissions.allow` rules in `~/.gemini/antigravity-cli/settings.json`, e.g. `command(git)`, `command(regex:npm run (build|lint|test))`, `write_file(src/)`; or `--dangerously-skip-permissions`.
- **Soft-deny trap (important):** in headless mode a tool needing approval it cannot get is *skipped*, the run continues and **exits 0**, with a notice on stderr.
- Modes: `--mode accept-edits|auto|plan`; `auto` requires the terminal sandbox (Windows since v1.4.4) and is unavailable on business/enterprise accounts.
- Custom agents: `--agent <name>`, definitions in `.agents/agents/*.md` (workspace) or `~/.gemini/config/agents/*.md` (global).
- Config split — **critical for isolation**:
  - CLI-only: `~/.gemini/antigravity-cli/settings.json`
  - Shared with IDE/App: `~/.gemini/config/{rules,agents,skills,hooks.json,mcp_config.json}`
  - Per-workspace: `<repo>/.agents/{rules,agents,skills,hooks.json,mcp_config.json}`
- Auth: headless uses cached credentials; first use needs one interactive `agy` login (Windows Credential Manager). `GEMINI_API_KEY` + `modelProvider: "gemini"` is the key-based alternative.
- As of 2026-06-18 Google moved free/AI-Pro/Ultra access from Gemini CLI to `agy`.

---

## 3. Proposed mechanism: shell out, no new app

Both harnesses already have a shell tool, so the bridge is permissions + rules + artifacts. No MCP server, no third-party app.

**Direction A — architect delegates work**

```
agy -p "<plan step>" --agent architect --model <slug> --effort high --print-timeout 45m
   └─ runs (as a tool call) →
        opencode run -m opencode-go/deepseek-v4.1-flash --format json --auto \
            --file docs/superpowers/plans/<plan>.md \
            "Execute the plan. Do not make design decisions. Report the diff and test results."
```

**Direction B — executor escalates an ambiguity**

```
opencode run -c -m opencode-go/deepseek-v4.1-flash \
    "The plan says X but the code does Y. Run: agy -p '…' --continue --output-format json and follow the verdict."
```

**Memory** (no shared session exists; text is the wire): `agy --continue` for the architect's conversation, `opencode run -c` for the executor's.

**Artifacts** (already the repo convention, so the executor never needs the architect's 1M-token context):

```
spec   docs/superpowers/specs/YYYY-MM-DD-<topic>-design.md
plan   docs/superpowers/plans/YYYY-MM-DD-<topic>-plan.md
log    docs/superpowers/plans/<topic>-execution-log.md   (round, plan step, diff --stat, test output, verdict)
```

**Bounded audit loop:** execute → return `git diff` + test output → architect verdict → re-delegate with the verdict attached. Cap: **2 rounds**, then stop and ask the human.

**Isolation for the pilot** (so the GUI keeps working exactly as today):

- Touch: `<repo>/.agents/agents/architect.md` (+ optional `.agents/hooks.json`, `.agents/mcp_config.json`), and one narrow `command(opencode)` rule in the CLI-only `settings.json`.
- Do **not** touch: `~/.gemini/config/*` (shared with IDE/App), global `~/.config/opencode/opencode.jsonc`.
- Consequence: opt-in invocation (`agy --agent architect`, ideally behind an `arch.cmd` on PATH). Truly "automatic on all projects" requires global rules — the exact thing that leaks into the IDE. Prove isolated first.

---

## 4. Rejected alternatives (and why)

| Option | Verdict |
|---|---|
| **MCP bridge server** (one small stdio server, each side sees only the other's tool) | Better ergonomics (typed results, diff capture, recursion-proof by construction, no dependency on models choosing to shell out). ~200 lines. Deferred: only worth it if plain-text handoff proves lossy. |
| **PAL MCP / Zen MCP** (~12k★) | Closest third-party fit, but shaped wrong: one *host* CLI + provider APIs; linkable CLIs are `claude`, `codex`, `gemini` — no OpenCode, no Antigravity. Last commit 2025-12-15 (**secondary source, unverified**) — ~1 year stale. |
| **Antigravity SDK** (`pip install google-antigravity`) | The right base *if* we ever build a real product (programmatic agent loop, MCP + custom tools). Too heavy for this. |
| **Claude Code plugin routes / LLM gateway** | Not applicable: we are not routing one CLI's model traffic; we are splitting *roles*. |

---

## 5. Traps I already know about

1. **Soft-deny exits 0.** If `command(opencode)` isn't allowed, the architect thinks it delegated. The run looks successful. Detectable only on stderr / `status`. Needs an explicit check.
2. **Dirty tree.** ~20 modified files right now. Any `git diff` audit will mix the feature with pre-existing work. Must start from a clean branch or a committed baseline.
3. **Role leakage via shared files.** Root `AGENTS.md` is read by the Antigravity IDE, `agy`, *and* OpenCode. One policy file cannot serve two roles. Hence `.agents/` (Antigravity-only) + a separate OpenCode agent profile.
4. **Recursion.** Nothing stops the executor, told to "ask the architect", from running `agy`, which runs `opencode`, … Needs a depth guard (env var) or a hard rule.
5. **Gradle is the arbiter and it's slow.** A full round trip costs a compile + unit tests (minutes). Two rounds per task = real wall-clock. Is test green a sufficient "done" signal for this repo?
6. **No shared context.** `--continue` is not a shared session. It is text in, text out; the architect must be told what changed, and the executor cannot see *why*.
7. **Concurrency.** Unknown whether two `agy -p --continue` processes can target the same conversation safely, and whether `--continue` is keyed by cwd. Unverified.
8. **Secrets.** This repo has signing keys and an `APK/` dir; headless agents running shell commands can read anything readable by the user. `.gitignore` and permission scoping need review.
9. **Windows specifics.** `--mode auto` needs the terminal sandbox; Windows support started v1.4.4 and is untested here. Path/quoting differences under Git Bash vs PowerShell are a live risk for the exact command strings above.
10. **Cost may not land as expected.** If the architect reads the codebase to write the plan, *its* tokens may dominate. The saving depends on the executor absorbing the long, iterative part.
11. **Untrusted content.** Vehicle telemetry/logs and repo text flow into the architect's context. Prompt-injection surface is low-stakes here but non-zero.

---

## 6. Open questions (answer these)

**Q1 — Transport.** Is shell-out genuinely enough for a 2-round audit loop, or does text-only handoff lose too much (diff fidelity, exit status, truncation of long test output) such that the MCP server is required from day one?

**Q2 — Architect model.** Which `agy` slug and `--effort` is "the thinker"? Requires `agy models` output on this account. Is a Pro-class model actually available on this plan, or only Flash-class?

**Q3 — Isolation vs automation.** `.agents/` is workspace-scoped and committable. Should the pilot config be committed (team-shared, but then the repo carries harness policy) or gitignored (machine-local)? And is per-project opt-in acceptable, or does the whole thing lose its point without global rules?

**Q4 — Branch policy (unresolved by the human).** Executor works in the current checkout, or on a throwaway branch/worktree the architect reviews? My guess: branch, not worktree — a fresh worktree costs a full Gradle rebuild every round.

**Q5 — Definition of done.** Are green unit tests enough for a round to pass audit? Who runs them — executor (cheap, but it is grading its own homework) or architect (expensive, slow, but independent)?

**Q6 — Memory mechanics.** Does `agy --continue` scope to cwd? Can two processes share a conversation? Is the warm `--input-format stream-json` daemon worth the complexity versus cold `-p` calls?

**Q7 — OpenCode JSON output.** Does `opencode run --format json` return tool calls, cost, and full assistant text in a stable envelope? (**Unverified** — needs one real run.) If it doesn't, the architect is auditing prose.

**Q8 — Failure handling.** Rate limit, auth expiry, or `status != SUCCESS` mid-loop: retry, fall back to another provider (`cosmosin/deepseek-v4.1-flash`, `relace/deepseek-ai/DeepSeek-V4.1-Flash-1017`), or halt?

**Q9 — Stop conditions.** Two rounds then human — right number? What exactly gets handed to the human (spec, plan, execution log, diff)?

**Q10 — Is it actually cheaper?** Take one real task, run it both ways, compare token spend and wall-clock. If the architect's planning reads dominate, say so plainly.

---

## 7. Acceptance tests for the pilot

| # | Test | Expected |
|---|---|---|
| 1 | `agy --version`; `agy models` | Installed; slugs enumerated (feeds Q2) |
| 2 | `agy -p "reply with the single word: ok" --output-format json` | `status: SUCCESS`, `response: ok` |
| 3 | `opencode run -m opencode-go/deepseek-v4.1-flash --format json "reply ok"` | Valid JSON envelope, captures cost/tool data (feeds Q7) |
| 4 | Architect (allowed `command(opencode)`) delegates a no-op task | Executor output appears in the architect's turn |
| 5 | Same, **with the permission removed** | Delegation must **fail loudly**, not soft-deny silently (feeds Trap 1) |
| 6 | Executor hits an ambiguity, calls `agy -p … --continue` | Verdict returns; depth guard stops a second hop |
| 7 | Full loop on a throwaway task in a scratch repo | Clean tree, 1 round, log written, GUI untouched |
| 8 | Open Antigravity IDE after all of the above | Normal behaviour, no architect rules applied |

---

## 8. How to hand this over

```
# terminal reviewer (strong model, independent)
opencode run -m anthropic/claude-opus-5-5 --file docs/superpowers/specs/2026-11-28-architect-executor-handoff-assessment.md \
  "Assess per §0. Answer §6. Do not implement."
```

or paste the file into an Antigravity session / another vendor's chat. The brief is self-contained: it carries the environment facts, the design, the rejections and the questions.
