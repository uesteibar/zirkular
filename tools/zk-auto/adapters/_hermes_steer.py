"""Puts one text into the turn that runs in a Hermes session, for `steer` of the Hermes adapter.

It needs Hermes' own Python and modules, so the adapter runs it with `hermes --run-module`. stdin is
{"session": id, "text": ...}; each line of stdout is {"status": ...}, and the last one counts. It never
starts a gateway."""
import asyncio
import json
import sys

SECONDS = 15
WAITS_ON_A_PERSON = ("prompts", "pending_connection", "open_requests")


def say(status):
    print(json.dumps({"status": status}), flush=True)


async def send(endpoint, session, text):
    from hermes_cli.gateway_client import connect_gateway
    async with connect_gateway(endpoint) as client:
        snapshot = await client.rpc("session.resume", session_id=session, omit_messages=True)
        if any(snapshot.get(name) for name in WAITS_ON_A_PERSON):
            return say("asking")  # it could take the text as the answer to its prompt
        if not snapshot.get("running"):
            return say("idle")
        say("sending")  # from here on the text may be in, whatever happens
        # `redirect`, not `steer`: a terminal command in the foreground moves to the background, so
        # the model reads the text now and not when the command ends.
        answer = await client.rpc("session.redirect", session_id=session, text=text,
                                  execution_generation=snapshot["execution_generation"])
        say(answer.get("status"))


def main():
    from hermes_cli.gateway_runtime import discover_gateway_endpoint
    from hermes_constants import get_hermes_home
    call = json.load(sys.stdin)
    found = discover_gateway_endpoint(get_hermes_home().resolve())  # discovery only
    if found.state != "ready":
        return say("no-gateway")
    asyncio.run(asyncio.wait_for(send(found.endpoint, call["session"], call["text"]), SECONDS))


if __name__ == "__main__":
    main()
