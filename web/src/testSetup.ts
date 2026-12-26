// jsdom has no layout. ProseMirror measures the caret with Range.getClientRects, and Tiptap runs its focus scroll
// in a requestAnimationFrame, so a frame that lands while an editor is still mounted throws from outside the test.
// Only the methods jsdom lacks are filled in, and only where Range exists (the jsdom environment, not node).
if (typeof Range !== 'undefined') {
  const range = Range.prototype as Partial<Range>
  range.getClientRects ??= () => [] as unknown as DOMRectList
  range.getBoundingClientRect ??= () => new DOMRect(0, 0, 0, 0)
}
