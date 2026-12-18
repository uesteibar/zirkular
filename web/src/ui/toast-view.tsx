import { dismissToast, useToast } from './toast'
import { Icon } from './icons'

export function ToastView() {
  const toast = useToast((s) => s.toast)
  if (!toast) return null
  return (
    <div className={'toast' + (toast.leaving ? ' out' : '')} role="status">
      <Icon name={toast.icon} />
      <span>{toast.message}</span>
      {toast.undo && (
        <button
          onClick={() => {
            const undo = toast.undo
            dismissToast(toast.id)
            undo?.()
          }}
        >
          {!toast.actionLabel && <Icon name="undo-2" size="sm" />}
          {toast.actionLabel ?? 'Undo'}
        </button>
      )}
    </div>
  )
}
