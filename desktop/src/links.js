// Runs in the top frame only. A click that would replace the page with another
// site opens a new window instead: the app hands that to the default app.
addEventListener('click', (event) => {
  if (event.defaultPrevented || event.button !== 0) return
  if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
  const link = event.target instanceof Element && event.target.closest('a[href]')
  if (!link || link.isContentEditable || link.hasAttribute('download')) return
  if (link.target && link.target !== '_self') return
  if (link.origin === location.origin) return
  event.preventDefault()
  window.open(link.href, '_blank', 'noopener,noreferrer')
})
