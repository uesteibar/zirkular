export const goneText = (names: string[]) => {
  const one = names.length === 1
  return `${names.join(', ')} ${one ? 'is' : 'are'} no longer on the server, so ${one ? 'it was' : 'they were'} taken off. Your text is kept.`
}

/** Says which files of a restored draft could not come back with it. */
export function GoneFiles({ names }: { names: string[] }) {
  if (!names.length) return null
  return (
    <p className="draft-gone" role="status">
      {goneText(names)}
    </p>
  )
}
