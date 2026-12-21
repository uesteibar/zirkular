/** A row with a label and an on/off switch. The whole row is the button. */
export function Switch({
  label,
  on,
  onChange,
  disabled,
  className = 'disp-row disp-switch',
}: {
  label: string
  on: boolean
  onChange: () => void
  disabled?: boolean
  className?: string
}) {
  return (
    <button className={className} role="switch" aria-checked={on} disabled={disabled} onClick={onChange}>
      <span>{label}</span>
      <span className={'sw' + (on ? ' on' : '')} aria-hidden="true" />
    </button>
  )
}
