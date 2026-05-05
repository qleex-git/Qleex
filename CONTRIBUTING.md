# Contributing to Qleex

## First-clone setup

After cloning, wire the local git hooks once:

```bash
bash scripts/setup-git-hooks.sh
```

This sets `core.hooksPath = .githooks/` for this clone, which enables:

- **`commit-msg`** — rejects commit headers that don't match Conventional
  Commits (`<type>[(<scope>)][!]: <subject>`, ≤100 chars).
- **`pre-commit`** — runs `./gradlew ktlintCheck` if any `.kt` files are
  staged. No-op for docs/yml/sql-only commits.

Both hooks have a `git commit --no-verify` escape hatch; CI re-runs both
checks at PR time so bypassing locally is safe but visible.

## Git workflow

- Feature branches from `master`
- Conventional commits: `feat()`, `fix()`, `refactor()`, `test()`, `docs()`
- Squash merge preferred

## PR checklist

Before requesting review, verify all items:

- [ ] `./gradlew test` green
- [ ] `./gradlew ktlintCheck` green
- [ ] No `@Value` in production code (use `@ConfigurationProperties` instead)
- [ ] No hardcoded secrets or credentials
- [ ] Golden test added if API response shape changed
- [ ] If `.editorconfig` ktlint rules changed: explanation in PR body

## Lint enforcement

### ktlint non-regression boundary

ktlint enforces formatting rules on **main sources** (`src/main/kotlin`). This is a **non-regression boundary**, not a quality milestone — it prevents new violations, not retroactively fixes all existing patterns.

**Enabled rules** (new code must comply):
- `no-wildcard-imports` — explicit imports only
- `no-unused-imports` — no dead imports
- `import-ordering` — lexicographic import order

**Disabled rules** (deferred to B7.1):
- Formatting preference rules (wrapping, signatures, line length) — documented in `.editorconfig`
- Test source formatting — test patterns (MockMvc chains, mock injection) generate false positives

**Running locally**:
```bash
./gradlew ktlintCheck          # Check violations
./gradlew ktlintFormat         # Auto-fix (import ordering, unused imports)
```

### ArchUnit architecture tests

Architecture boundary enforcement runs as part of `./gradlew test`. See `src/test/kotlin/com/qleex/architecture/ArchitectureTest.kt`.

## Architecture rules

See `docs/CODE_STYLE.md` for:
- Layer dependency direction (Controller → Service → QueryService → Policy → Repository → Entity)
- Naming conventions (`*CommandService`, `*QueryService`, `*Policy`, `*Assembler`, etc.)
- KDoc requirements (why, not what)

See `docs/COMMAND_CONTRACT_TEMPLATE.md` for command method structure (decision framework, not fixed sequence).

## Document classification

| Type | Examples | Binding? |
|------|----------|----------|
| **Policy** (governance) | CONTRIBUTING.md, CODEOWNERS | Yes — PR reviewer enforces |
| **Design guidance** (advisory) | COMMAND_CONTRACT_TEMPLATE.md, PAGINATION_STRATEGY.md, CODE_STYLE.md | Advisory — informs design, not blocking |
| **Execution control** (program) | PRIOR_WORK_AUDIT.md | Binding for refactor program — downstream batches must check status |
