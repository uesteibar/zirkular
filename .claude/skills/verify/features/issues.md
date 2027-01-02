# Issues of a project

The board of a project lists its issues by status. A human files a new issue, and sets its status and
assignee.

## Sub-features

- `list`: issues grouped by status, with tabs or views.
- `new`: a title is enough; project, status, assignee and more can be set.
- `status` and `assignee`: changed from the list or the issue. An issue that an agent holds changes status only
  by that agent.

## How to get to it

Web: the sidebar link with the project's name, then the tab `All issues`; key `c` opens `New issue` anywhere.
Android: `Projects`, the project, then `New issue`.

## Driving it

Preconditions: the baseline.

- **File an issue on the web, then set status and assignee.**

  ```js
  await p.go("zirkular");
  await p.page.getByRole("link", { name: "Zirkular", exact: true }).first().click();
  await p.page.getByRole("tab", { name: "All issues" }).waitFor();
  await p.page.keyboard.press("c");
  const dialog = p.page.getByRole("dialog", { name: "New issue" });
  await dialog.getByRole("textbox", { name: "Issue title" }).fill("Filed from the web");
  await dialog.getByRole("button", { name: /^Create issue/ }).click();
  await dialog.waitFor({ state: "hidden" });
  await p.waitFor("Filed from the web");
  await p.shot("filed");
  const { issues } = await tool(env, "forge", "list_issues", {});
  const { key } = issues.find((i) => i.title === "Filed from the web");
  await p.go(key);
  await p.page.keyboard.press("s");
  await p.page.getByRole("option", { name: /^In progress/ }).click();
  await p.page.keyboard.press("a");
  await p.page.getByRole("option", { name: /^Forge/ }).click();
  await new Promise((r) => setTimeout(r, 1000));
  await p.shot("moved");
  console.log((await rest(env, "unai", "GET", `/api/issues/${key}`)).issue);
  ```

  A message says `ZIR-21 created`. The issue has `status` `in_progress` and Forge as `assignee_id`.

- **File an issue on Android.**

  ```sh
  z tap "Projects"
  z tap "Zirkular"
  z tap "New issue"
  z tap "Issue title"
  z text "Filed from the phone"
  z tap "Create"
  z shot filed-phone
  ```

  The list shows it under `Todo` and a message says `ZIR-<n> created`. Read it with
  `rest(env, "unai", "GET", "/api/issues")`, which returns an array.

## Gotchas

- The sidebar has the project's name and other links with the same word: take the link by its exact name.
- The phone app opens on the screen it was left on. `z ui` says where you are; `z key BACK` goes up.
