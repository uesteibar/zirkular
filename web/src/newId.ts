/** A made-up id, also good as a write's key (law 40). Not `randomUUID`: a server reached by plain http on a LAN has none. */
export const newId = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`
