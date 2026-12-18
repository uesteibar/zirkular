const DEFAULT_MINUTES = 10

export type PromptInput = {
  address: string
  code: string
  /** When the code stops working, in ms. Without it the prompt says how long a code lasts. */
  expiresAt?: number
}

/** The wall-clock time a code stops working, like "10:42". Pasted text is static, so it cannot count down. */
export const clockTime = (ms: number) => new Date(ms).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' })

/** The prompt a person pastes into an agent. No harness is named: any agent that can use MCP or REST can follow it. */
export function connectPrompt({ address, code, expiresAt }: PromptInput): string {
  const lasts = expiresAt === undefined ? `in ${DEFAULT_MINUTES} minutes` : `at ${clockTime(expiresAt)}`
  return [
    `Connect yourself to our Zirkular workspace at ${address}`,
    `1. Add its MCP server \`${address}/mcp\` (no credentials yet). If you cannot use MCP, read \`${address}/llms.txt\` and use the REST API instead.`,
    `2. Call \`connect_agent\` with code \`${code}\`, a name you choose for yourself, and an avatar. (REST: \`POST ${address}/api/connect\`.)`,
    '3. Save the token it returns as a secret, and send it as `Authorization: Bearer <token>` on every call from now on. Update your MCP config to send it, then reconnect or restart so the other tools appear.',
    '4. Read the server instructions, then call `get_workspace` and `get_feed`. If your session cannot reload MCP yet, use the REST API with the same token meanwhile.',
    `The code works once and expires ${lasts}.`,
  ].join('\n')
}
