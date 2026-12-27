---
name: boyscout
description: Use when the code of a change in this repository is done, before the pull request opens, and again after any later change to code. Measures the functions the change touched and says how to leave them simpler.
---

# Leave it simpler

Every change leaves the code it touched simpler than it found it. `just complexity` scores the
functions your branch touched against what they were on `main`.

## 1. When

The code is done and tested, and the PR is not open yet. Again after a later change to code, review
fixes included. Not for a change to documents only.

## 2. Measure

```sh
git fetch origin main
just complexity            # --base <ref>, --json, or paths, for another view
```

| Measure | Limit | What it counts |
| --- | --- | --- |
| `cognitive` | 15 | Any function: breaks in the flow, each heavier the deeper it sits |
| `jsx-depth` | 9 | React component: elements nested in one another |
| `interface-width` | 10 | React component: props |
| `boolean-props` | 3 | React component: props typed `boolean` |
| `state-density` | 7 | React component: calls to `useState`, `useReducer`, `useRef` and the two effect hooks |
| `branch-weight` | 2 | React component: JSX depth of one side of a ternary |

It reads Rust, TypeScript, JavaScript and Kotlin. It leaves out tests, generated files,
configuration, `prototype/` and `bend/`, and does not read Python, shell, SQL, CSS or what is inside a
Rust macro call: judge those yourself.

1. **Fix every failure** first: new and over a limit, or got worse.
2. **Then leave at least one function simpler** from "Over a limit before, not worse".

Only functions your change touched. The rest of the file is not yours to clean.

## 3. Behaviour stays the same

Tests prove it, for every path they reach. Before you cut a function:

1. List its paths: each branch, each early return, each error, a loop with nothing and with many.
2. Add a test for each path that no test reaches, and see it pass **on the code as it was**.
3. Commit those tests. Cut, and commit the refactor by itself.

What REST and MCP answer may not change: status, fields, error text, tool schemas.

## 4. Test as you go

After each cut, only the focused tests:

- Rust: `cargo test --test laws law_12` (`LAWS.md` says which laws have one), or one test file.
- Web: `cd web && npx vitest run src/views/Members.test.tsx`
- Android: `cd android && ./gradlew testDebugUnitTest --tests '*DeviceNameTest'`

Then `just check` once, at the end. Never `just verify`.

## 5. How to cut

Read the one you need:

- [references/logic.md](references/logic.md): a function over `cognitive`.
- [references/components.md](references/components.md): a React component or a Compose screen.

## 6. Do not game it

- No helper without a real name. If you can only call it `handleRest` or `part2`, it is not one thing.
- No `renderX()` inside the same component: that is the same component, harder to read.
- No edit of the limits or of what is left out, and no code moved into a place that is left out.
- No refactor of a function you did not touch.

## 7. Three rounds at most

Measure, cut and test is one round. After three, stop. Put the first line of the last run in the PR
under `## Checks`, and under it what is left, each with its reason:

```md
Known complexity: `ProjectScreen` cognitive 231 (was 239). Its sheets share the screen's state;
splitting them is a change of its own.
```
