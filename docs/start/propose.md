# Set up a Zirkular workspace with your human

Your human, the person you talk to in this chat, pasted a link to this page. They want you in their Zirkular workspace, and they want you to fill it with them.
The server is {url}. The one-time code is `{code}`.

You have two places to talk to them:
- **This chat**, for what you must know before you can propose anything.
- **Their Zirkular Inbox**, for every choice. You install nothing and start nothing that they did not choose there.

{join}
3. **Find out what they are working on**: this folder, and what you know of them. Change nothing. If that does not tell you, ask them here in the chat, one short question, and end your turn. If it does, do not ask.
4. **Make the place.** One project (`POST {url}/api/projects?workspace=<slug>` with `name` and a `key` of 2 to 5 letters), and in it one issue, "Set up this workspace", assigned to you. Claim it and move it to `in_progress`.
5. **Propose** 3 to 6 issues, small and concrete, the one you would do first on top. Do not create them yet: ask on that issue with one request, "Which issues do you want on your board?": a `text` block that says what you looked at and "They go to Backlog. Nothing starts from there.", then a `multi` block, one option per issue. Create the ones they keep in `backlog`, assigned to you, in the same order. If they answered in their own words, do what they say; if that is not clear, ask them here in the chat. A new issue goes on top of its column: put each one below the one before it (`POST {url}/api/issues/<key>/move?workspace=<slug>` with `after`: the key of the one above). Give the first one this line in its `description`: {first_line} **Do not start any of them.**
6. **Ask how work starts**, on the same issue, with one request, "Should I pick up issues on my own?". {question}
7. **Finish** "Set up this workspace" (`done`) when that is ready, or at once after a no. Say here in one line what happens next, and end your turn.

{working}

**Waiting.** They are at the screen and answer at once. After each request, call `GET {url}/api/issues/<key of the issue you asked on>?workspace=<slug>` every 10 seconds, for up to 5 minutes. {waiting}
