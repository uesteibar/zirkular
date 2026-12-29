// Runs in the top frame only. A click on a link to another site opens a new
// window here: the app hands that to the default app. Left to WebKit on a Mac, a
// `target="_blank"` click is a navigation first, which the app refuses. There is
// one window, so a modifier key means the default app too.
addEventListener('click', (event) => {
  if (event.defaultPrevented || event.button !== 0) return
  const link = event.target instanceof Element && event.target.closest('a[href]')
  if (!link || link.isContentEditable || link.hasAttribute('download')) return
  if (!['', '_self', '_blank'].includes(link.target)) return
  if (link.origin === location.origin) return
  event.preventDefault()
  window.open(link.href, '_blank', 'noopener,noreferrer')
})
