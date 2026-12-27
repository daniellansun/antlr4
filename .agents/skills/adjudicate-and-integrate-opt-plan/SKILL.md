---
name: adjudicate-and-integrate-opt-plan
description: Run an evidence-grounded comparative study, fork-parity audit, or third-party review adjudication and integrate verified conclusions into doc/opt-plans/. Use when evaluating external parser/collection designs, auditing an upstream/fork baseline, adjudicating a review of an optimization roadmap, or merging findings into the master roadmap. Do NOT use for general PR code-quality reviews (use grok-code-review instead) or direct Java feature implementation.
---

# Comparative Audit, Forensic Review Adjudication & Roadmap Integration

Use this workflow whenever researching an external codebase for clean-room takeaways, auditing parity against another ANTLR 4 fork, or adjudicating a review of `doc/opt-plans/unified-comparative-optimization-plan-and-roadmap.md`.

## Step 1: Lock Scope & Baseline
1. Identify the target master roadmap in `doc/opt-plans/` and any review/comparison documents in `doc/` or `doc/perf-reports/`.
2. Record the current repository `HEAD` and confirm no unrelated files are modified.
3. Classify external projects by license (BSD-3-Clause, MIT, Apache-2.0, GPLv2+) upfront to enforce clean-room boundaries before reading or drafting designs.

## Step 2: Partition & Forensically Verify Every Claim
Partition proposals or review items by technical domain (e.g., ALL(\*) prediction/closure, Lexer/streams/IntervalSet, tables/concurrency/JOL/C2, codegen/ATN/Tool/Maven, provenance/numbers/gates). For every item:
1. **Verify against live repository artifacts:** Check exact `file:line` in current source, `.class` bytecode via `javap -c -p`, live JOL object layouts (COOPS + non-COOPS) when layout is in question, and in-repo benchmark reports. Before deferring or rejecting a hot-path proposal based on assumed existing-path coverage (e.g., `fastEdges` hit rates on warm parser DFAs), run a fast empirical live probe over benchmark corpora to measure actual coverage.
2. **Never rubber-stamp or blindly reject:** Explicitly classify each review item or external mechanism as:
   - **`ACCEPT` / `PARTIALLY ACCEPT`:** State the exact defect or gap confirmed in the repo/doc and the precise technical remedy.
   - **`REJECT`:** Cite exact source lines, bytecode, JOL output, or benchmark proof refuting the claim or showing why the mechanism violates performance, soundness, C2, or ABI constraints.
3. **Check for adjacent latent defects:** While inspecting the target code path, verify sentinel values, edge cases, and concurrency ordering around the touched logic (not just the narrow line mentioned in the review).

## Step 3: Enforce Clean-Room & Evidence Hygiene
- Keep external source/template references strictly inside comparative analysis (§1) and explicit rejection registries (§9); write implementation sections (§3–§8) purely as clean-room ANTLR 4 specifications with zero external template line citations.
- Label every unmeasured gain explicitly as `Projected`, `Inferred`, or `Exploratory`; remove marketing slogans or unverified peer-review attestations.
- Record every intentional behavioral change in the Behavioral Change Register.

## Step 4: Integrate Bottom-Up Into the Master Roadmap
Edit the target roadmap **from bottom sections to top sections** (e.g., §10 → §9 → §8 → … → §1 → Header) so upper-file line numbers remain exact across sequential edits:
1. Synchronize every modified proposal across its detail section, §1.3 Master Proposal Matrix (keeping Priority and Phase/Deps columns distinct), §2.1 layout tables, §10.1 Phase Schedule, §10.2 modularity watchlist, and §10.3 verification gates.
2. Do not leave fragmented superseded plan files once consolidated (unless the user asks to retain a review file or archived baseline).

## Step 5: Run Automated Integrity Audit
Run a verification script over the updated roadmap checking all of the following:
- Zero control characters (other than `\t`/`\n`).
- Balanced fenced code blocks, inline code spans, and unescaped math `$` delimiters.
- Zero GFM table column-count mismatches or unescaped pipes inside cells.
- 100% of internal TOC / section anchors resolve to actual headings.
- Exact 1-to-1 bijection (IDs and phase assignments) between the Master Proposal Matrix and the phased schedule.
- Exact count and numbering of explicit rejections, opt-in `Target` flags, and lint warning codes.
- Zero forbidden residual claims or external template/source line citations inside implementation sections.
- `git status -s` confirms ONLY the intended documentation file(s) changed.

## Success Criteria
- Automated integrity audit exits with `0` errors.
- Final report to the user presents accepted changes, any newly discovered latent hazards, and refuted/rejected items—each backed by concrete file/symbol/data proof.
- No unintended files are modified, and no `git commit`/`git push` runs without explicit user approval.
