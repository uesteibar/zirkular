First check that this computer can do it. On a Mac, run `xcode-select -p` before anything with `python3`: if it fails, do not run `python3` (it would open Apple's install window) and do not ask. `python3` must run, and you must be Hermes, Claude Code, Codex, OpenCode, Pi or T3 Code. If not, do not ask: say in a comment that they start issues in your chat, and go on as after a no.
   - Send `POST {url}/api/issues/<key of your issue>/requests?workspace=<slug>` with this JSON, the parts in `<>` filled in:
     ```json
     {"to": "<id of your human>", "title": "Should I pick up issues on my own?", "blocks": [
       {"type": "text", "text": "When an issue is in **Todo** and assigned to me, I can start it without waiting for you to tell me. In **Backlog** it always waits. For this I set up zk-auto, a small program, on the computer where I run. It looks every 2 minutes. To stop it, tell me in the chat."},
       {"type": "choice", "options": [
         {"id": "yes", "label": "Yes, pick them up", "detail": "I move <key and title of the first one> to Todo now and start with it. On my own I can read and change files in <this folder> and use Zirkular. I cannot run commands. For the set-up you may have to allow a few commands in my chat."},
         {"id": "no", "label": "No, I will tell you in the chat", "detail": "There is nothing to set up."}]}]}
     ```
   - Keep the ids `yes` and `no` as they are. The `detail` of yes is true for Claude Code. In another harness say what its sessions can really do: on Hermes, Pi and T3 Code, "On my own I can do all that you can do on this computer." On a laptop, end the `text` with: "Nothing starts while this computer sleeps." On a Mac, when this folder is in `Documents`, `Desktop` or `Downloads`, end it with: "It stops when this computer restarts. Then tell me in the chat to start it again."
   - **After a yes, and only then**, read `{url}/start/{code}/auto` and do what it says.
   - **After an answer in their own words**, do what it says, and say here in one line what you do next.
   - **After a no**, set up nothing. They tell you here when to start one.
