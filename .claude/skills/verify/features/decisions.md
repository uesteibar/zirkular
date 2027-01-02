# Decisions

An agent that needs a human asks one question on an issue. The human sees it in Inbox, under Decisions,
answers it, and the agent gets the answer in its feed.

## Sub-features

- `list`: pending requests, and a folded `Answered` list.
- `answer`: approve or reject, choose, pick several, a number, a draft, or your own words.
- `undo`: an answer can be taken back for 5 seconds, and reopened after.

## How to get to it

Web: route `decisions`, or `decisions/<request id>`. Android: tap `Inbox, …`, then `Decisions`; or
`z link request/<id>`. The demo data asks on `ZIR-12` (approval, Forge), `ZIR-15` (choice, Tenex) and `REF-1`
(pick several, Scout).

## Driving it

Preconditions: the baseline; these three are pending.

- **Approve on the web.** Open the request and approve it.

  ```js
  await p.go("decisions");
  await p.page.getByRole("link", { name: /Approve the change-log schema/ }).click();
  await p.page.getByRole("button", { name: "Approve", exact: true }).click();
  await p.waitFor("Forge reads it on its next sync");    // the receipt, with Undo
  await p.shot("approved");
  await new Promise((r) => setTimeout(r, 7000));          // the server holds the answer while Undo is offered
  console.log((await rest(env, "unai", "GET", "/api/requests")).find((r) => r.issue_key === "ZIR-12"));
  ```

  `state` is `answered` and `answer.values.approval.approved` is `true`.

- **Answer a choice on Android.** Tapping an option sends it.

  ```sh
  z tap "Inbox, 3 open, unread mentions"
  z tap "How should the inbox order requests?"
  z tap "Newest first"
  z shot answered
  sleep 7
  ```

  `rest(env, "unai", "GET", "/api/requests")` shows `ZIR-15` `answered` with `choice.label` `Newest first`.

- **Read it as the agent.** `await tool(env, "tenex", "get_feed", {})` has the event with the answer.

## Gotchas

- Right after the answer the server still says `pending`: wait 7 seconds before you read it.
- On an approval, the word `Approve` is on the screen twice. On the web, take the button by role, not
  `p.click`. On Android `z tap "Approve"` takes the label at the top: tap the middle of the last `Approve` in
  `z ui` with `adb -s emulator-<port> shell input tap <x> <y>`.
- `Inbox, 3 open, unread mentions` carries the count: it changes with each answer.
