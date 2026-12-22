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
