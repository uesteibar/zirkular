import { useCallback, useEffect, useState } from 'react'
import { api, type Device } from '../api'
import { Icon } from '../ui/icons'
import { relLong, useNow } from '../ui/time'
import { showToast } from '../ui/toast'
import { PhoneSheet } from './PhoneSheet'

const PLATFORM_LABEL: Record<string, string> = { android: 'Android' }

const messageOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback)

function DeviceRow({ device, now, onRevoke }: { device: Device; now: number; onRevoke: (d: Device) => void }) {
  const [confirming, setConfirming] = useState(false)
  return (
    <div className="dv-row">
      <Icon name="smartphone" size="sm" />
      <div className="dv-text">
        <div className="dv-name">{device.name}</div>
        <div className="dv-meta">
          {PLATFORM_LABEL[device.platform] ?? device.platform} · last used {relLong(device.last_used_at, now)}
        </div>
      </div>
      {confirming ? (
        <span className="dv-acts">
          <button className="btn" onClick={() => setConfirming(false)}>
            Keep
          </button>
          <button className="btn primary" onClick={() => onRevoke(device)}>
            Revoke now
          </button>
        </span>
      ) : (
        <button className="btn" onClick={() => setConfirming(true)}>
          Revoke
        </button>
      )}
    </div>
  )
}

/** A human's signed-in phones, newest use first as the server orders them. */
export function DeviceList({
  devices,
  problem,
  now,
  onRevoke,
}: {
  devices: Device[] | null
  problem: string | null
  now: number
  onRevoke: (d: Device) => void
}) {
  if (problem)
    return (
      <div className="list-foot" role="alert">
        {problem}
      </div>
    )
  if (!devices) return null
  if (!devices.length) return <div className="list-foot">No phones signed in yet.</div>
  return devices.map((d) => <DeviceRow key={d.id} device={d} now={now} onRevoke={onRevoke} />)
}

function useDevices() {
  const [devices, setDevices] = useState<Device[] | null>(null)
  const [problem, setProblem] = useState<string | null>(null)
  /** A quiet load keeps the last list when it fails, so polling never flashes an error. */
  const load = useCallback(
    (quiet = false) =>
      api
        .devices()
        .then((list) => {
          setDevices(list)
          setProblem(null)
        })
        .catch((e) => {
          if (!quiet) setProblem(messageOf(e, 'Could not load your devices'))
        }),
    [],
  )
  useEffect(() => void load(), [load])
  return { devices, problem, load }
}

/** The Devices section of your own profile, with "Connect a phone". */
export function Devices() {
  const now = useNow()
  const { devices, problem, load } = useDevices()
  const [pairing, setPairing] = useState(false)
  const poll = useCallback(() => void load(true), [load])
  const close = useCallback(() => setPairing(false), [])
  const revoke = (d: Device) =>
    void api
      .revokeDevice(d.id)
      .then(() => {
        showToast(`${d.name} is signed out`)
        return load()
      })
      .catch((e) => showToast(messageOf(e, 'Could not revoke'), 'x'))
  return (
    <>
      <div className="box">
        <div className="box-h">
          Devices {devices && devices.length > 0 && <span className="n">{devices.length}</span>}
          <button className="btn box-act" onClick={() => setPairing(true)}>
            <Icon name="smartphone" size="sm" />
            Connect a phone
          </button>
        </div>
        <DeviceList devices={devices} problem={problem} now={now} onRevoke={revoke} />
      </div>
      {pairing && <PhoneSheet devices={devices} onPoll={poll} onClose={close} />}
    </>
  )
}
