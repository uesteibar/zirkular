// The app's own pages. Addresses and messages are only ever set as text.
const { invoke } = window.__TAURI_INTERNALS__

const byId = (id) => document.getElementById(id)
const views = ['setup', 'connecting', 'unreachable']
const address = byId('address')
const use = byId('use')

function show(view) {
  for (const id of views) byId(id).hidden = id !== view
  if (view === 'setup') address.select()
  if (view === 'unreachable') byId('retry').focus()
}

async function connect() {
  show('connecting')
  try {
    await invoke('connect')
  } catch (message) {
    byId('unreachable-error').textContent = message
    show('unreachable')
  }
}

byId('setup').addEventListener('submit', async (event) => {
  event.preventDefault()
  byId('setup-error').textContent = ''
  use.disabled = true
  use.textContent = 'Connecting…'
  try {
    await invoke('use_server', { address: address.value })
  } catch (message) {
    byId('setup-error').textContent = message
    use.disabled = false
    use.textContent = 'Connect'
    address.focus()
  }
})

// The app gives the top of its window to the page on a Mac only.
function holdWindow(strip) {
  // Less than this is a click by an unsteady hand, and a move would eat a double click.
  const DRAG_PX = 3
  strip.hidden = false
  strip.addEventListener('pointerdown', (down) => {
    if (down.button !== 0) return
    const done = new AbortController()
    const { signal } = done
    const move = (at) => {
      if (Math.hypot(at.clientX - down.clientX, at.clientY - down.clientY) < DRAG_PX) return
      done.abort()
      invoke('move_window')
    }
    window.addEventListener('pointermove', move, { signal })
    window.addEventListener('pointerup', () => done.abort(), { signal })
    window.addEventListener('pointercancel', () => done.abort(), { signal })
  })
  strip.addEventListener('dblclick', () => invoke('zoom_window'))
}

if (window.__ZIRKULAR_APP__?.os === 'mac') holdWindow(byId('strip'))

byId('retry').addEventListener('click', connect)
byId('change').addEventListener('click', () => show('setup'))

async function start() {
  const saved = await invoke('screen')
  address.value = saved.address ?? ''
  for (const element of document.querySelectorAll('.address')) {
    element.textContent = saved.address ?? ''
  }
  if (saved.change || !saved.address) show('setup')
  else connect()
}

start()
