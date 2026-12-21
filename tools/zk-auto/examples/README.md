# Example adapters

These adapters run zk-auto on other harnesses. The contract they follow is in [the zk-auto README](../README.md#harness-adapters).

They are maintained by the community. CI does not run them, and the Zirkular maintainers do not support them.
Read one before you use it, and copy it to a place of your own: `install` points the service at that file.

To add one, open a pull request with the file, and a section here that names you as its author.

## t3-code

One [T3 Code](https://t3.codes) thread per issue, through the `t3` command.
Author: Marcio Barrios, in [#71](https://github.com/uesteibar/zirkular/pull/71). Written against T3 Code 0.1.18.

Put two files in `~/.config/zk-auto/<profile>/`. The profile is any name you choose.

- `.env` has `ZIRKULAR_URL` and `ZIRKULAR_TOKEN`.
- `t3.json` maps each Zirkular project to a folder that is a T3 Code project:

```json
{"projects": {"ZIR": "/home/me/code/zirkular"}, "provider": "claudeAgent"}
```

`provider` is optional: it goes with a `--model` or a route that names none.

Then, with T3 Code running:

```
zk-auto install --profile <profile> --harness-cmd /path/to/t3-code
```

The agent in T3 Code needs the zirkular MCP server, with the same token as `.env`.

What to know:

- One session runs at a time, because the threads of a project share its folder. Answers to mentions are outside that limit.
- A project that is not in `t3.json` cannot run: zk-auto comments the reason on the issue, and tries again on the next pass. Map every project the agent can see.
- A Done issue keeps its thread: `t3` cannot archive one. The prompt asks the agent to settle it.
- While a thread waits for your input inside T3 Code, zk-auto holds comments and mentions back until you answer there.
- A usage limit counts as a failed turn: `t3` does not say it in a form the adapter can read.
- The thread id comes from the line `Thread <id>` that `t3 thread start` prints. It is not documented, so a new T3 Code version can break it.
