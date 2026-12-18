import type { AgentRequest } from '../replica/types'

export type ShownOption = { option: AgentRequest['options'][number]; /** Where it sits in the request, which is what an answer sends. */ index: number }

/** The options as they are listed: the recommended one first, the rest as asked. */
export function recommendedFirst(options: AgentRequest['options']): ShownOption[] {
  const all = options.map((option, index) => ({ option, index }))
  return [...all.filter((o) => o.option.recommended), ...all.filter((o) => !o.option.recommended)]
}
