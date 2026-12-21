import type { Env } from "./env";
import { createRelay } from "./relay";

const relay = createRelay();

export default {
  fetch: (request: Request, env: Env): Promise<Response> => relay(request, env),
};
