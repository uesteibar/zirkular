# Issue page

One issue: title, description, status, assignee and other properties, what an agent asks on it, and its
activity with comments.

## Sub-features

- `read`: properties, links to other issues, activity, newest first.
- `comment`: Markdown, pictures and mentions.
- `edit`: title and description, in place.
- `pickers`: status, assignee, epic, labels, due date, repeat.

## How to get to it

Web: route `issue/<KEY>` (`p.go("ZIR-7")`), or a row anywhere. Keys `T` title, `D` description, `S` status,
`A` assignee. Android: `z link ZIR-7`, or a row.

## Driving it

Preconditions: the baseline.

- **Comment and rename on the web.**

  ```js
  await p.go("ZIR-7");
  const title = p.page.getByRole("textbox", { name: "Title" });
  await title.fill("Renamed from the web");
  await title.press("Enter");
  await p.page.getByRole("textbox", { name: "Comment" }).click();
  await p.page.keyboard.type("Seen on the web");
  await p.click("Send comment");
  await p.waitFor("Seen on the web");
  await p.shot("commented");
  await new Promise((r) => setTimeout(r, 1000));
  const got = await rest(env, "unai", "GET", "/api/issues/ZIR-7");
  console.log(got.issue.title, got.comments.map((c) => c.body));
  ```

- **Comment on Android.**

  ```sh
  z link ZIR-7
  z tap "Add comment"
  z text "Seen on the phone"
  z tap "Send comment"
  z key BACK                          # hides the keyboard, so the activity is on screen
  z shot commented-phone
  ```

  `rest(env, "unai", "GET", "/api/issues/ZIR-7")` has the comment.

## Gotchas

- The web comment box is a rich editor: click it and type. `Send comment` stays off until it has text.
- Android pickers close with `Close`, not with BACK.
- The status picker of an issue that an agent holds says who moves it, and offers little.
