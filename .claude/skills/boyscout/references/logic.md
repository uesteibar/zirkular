# Cutting logic

Each `if`, loop, `match`, `switch`, `when`, ternary and `catch` costs 1, plus 1 for each level it
sits in. An `else` and each run of `&&` or `||` costs 1. Closures and inner functions count in the
function that holds them. So remove depth first.

## In this order

1. **Leave early.** Handle the case that ends, then go on at the outer level.
2. **Name a question.** A long condition becomes a function named for what it asks: `can_close(issue)`.
3. **Replace a ladder.** An `else if` chain over one value becomes one `match`, or a lookup table.
4. **Give a branch its own function** when it grew: the `match` stays a list of what can happen, and
   each function is named for its case.
5. **Split the steps.** Read and check, decide, write. The decision can be a function with no side
   effects and its own tests.

Keep the order of checks and writes. When two errors apply, the same one must still win.

## Rust

- `let Some(issue) = issue else { return Err(..) };` and `?` are guards: they cost nothing and replace
  an `if let` or a `match` that nests the rest of the function.
- A `match` arm with its own branches becomes a function that takes what the arm bound.
- For a command, the laws are the tests of the code as it was: run the ones that cover it before and
  after. A path that no law and no test reaches gets a test first.

## TypeScript and JavaScript

- Guard with `return` at the top. `?.` and a default value cost less than a nested `if`.
- A callback with branches of its own moves to module scope and gets a name.

## Kotlin

- `?: return` and `?.let` in place of `if (x != null)` around the rest.
- A `when` branch with its own branches becomes a function.
