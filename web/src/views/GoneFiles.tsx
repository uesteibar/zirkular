/** Says which files of a restored draft could not come back with it. */
export function GoneFiles({ names }: { names: string[] }) {
  if (!names.length) return null
  const one = names.length === 1
  return (
    <p className="draft-gone" role="status">
      {names.join(', ')} {one ? 'is' : 'are'} no longer on the server, so {one ? 'it was' : 'they were'} taken off. Your text is kept.
    </p>
  )
}
