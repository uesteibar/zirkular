export const SLUG_MIN = 2
export const SLUG_MAX = 32

const SHAPE = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/

/**
 * First segments of an address that are not a workspace: the server's own paths, and the pages outside every workspace.
 * The server refuses the same ones: each list is held to `android/parity/reserved-slugs.json`.
 */
const RESERVED: readonly string[] = ['api', 'assets', 'connect', 'demo', 'icons', 'invite', 'login', 'mcp', 'signup', 'start']

const ACCENTS = /\p{M}/gu

/** What was typed as a slug can be: lowercase letters without accents, digits, and one hyphen for anything between them. */
export const cleanSlug = (text: string) =>
  text
    .normalize('NFD')
    .replace(ACCENTS, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-/, '')
    .slice(0, SLUG_MAX)

/** The slug for a workspace called `name`: "My Home" → "my-home". Empty when the name has no letter a slug can hold. */
export const suggestSlug = (name: string) => cleanSlug(name).replace(/-$/, '')

/** Why `slug` cannot be one, or null. Whether another workspace has it only the server knows. */
export function slugProblem(slug: string): string | null {
  if (slug.length < SLUG_MIN || slug.length > SLUG_MAX || !SHAPE.test(slug)) {
    return `${SLUG_MIN} to ${SLUG_MAX} lowercase letters, digits and inner hyphens`
  }
  return RESERVED.includes(slug) ? `“${slug}” is an address Zirkular uses itself` : null
}
