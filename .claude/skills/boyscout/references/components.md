# Cutting components

## React

| Over | Cut |
| --- | --- |
| `jsx-depth`, `branch-weight` | A region, or one side of a ternary, becomes a component with a name, declared at module scope. |
| `state-density` | State and effects that change together become a hook named for what it keeps: `useDraft`. |
| `interface-width` | Props that always travel together become the thing they describe (`issue`, not `title`, `status`, `due`). Or the component is two. |
| `boolean-props` | Booleans that exclude each other become one union: `mode: 'create' \| 'edit'`. |
| `cognitive` | Decide before the `return`, move handlers into the hook, then see [logic.md](logic.md). |

Do not declare a component inside another: React mounts it anew on each render, and it still counts.

Keep `key`s, refs, focus and the order of effects. State moved into a child is lost when that child
leaves the screen.

## Compose

A composable is held to `cognitive` only.

- One named `@Composable` for each region of the screen: the bar, the list, the empty state, each sheet.
- State hoisted into a holder (`rememberNewIssueState()`), so the screen reads it and sends events.
- Keep `remember` keys and lazy list keys, and keep state above whatever can leave the composition.
