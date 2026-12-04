import { createContext, useContext, useCallback, useMemo, useState } from 'react'
import { CheckCircle2, AlertCircle, Info, X } from 'lucide-react'

const ToastContext = createContext(null)

// Counter that gives every toast its own id.
let lastToastId = 0

// How long a toast stays on screen. Errors (often with field errors) stay a little longer.
const TOAST_MS = 4200
const ERROR_TOAST_MS = 7000

const icons = {
  success: <CheckCircle2 size={18} color="var(--success)" />,
  error: <AlertCircle size={18} color="var(--danger)" />,
  info: <Info size={18} color="var(--info)" />,
}

export function ToastProvider({ children }) {
  const [toasts, setToasts] = useState([])

  const dismiss = useCallback((id) => {
    setToasts((current) => current.filter((toast) => toast.id !== id))
  }, [])

  // Shows a toast and removes it again after a few seconds.
  const push = useCallback((type, title, msg) => {
    lastToastId += 1
    const id = lastToastId
    setToasts((current) => {
      // Identical toasts already on screen (e.g. parallel failures with one cause) are shown once.
      const alreadyShown = current.some(
        (toast) => toast.type === type && toast.title === title && toast.msg === msg,
      )
      if (alreadyShown) return current
      // Keep the last four toasts and add the new one.
      return [...current.slice(-4), { id, type, title, msg }]
    })
    // A skipped duplicate gets this timer too; dismiss() then has nothing to remove.
    setTimeout(() => dismiss(id), type === 'error' ? ERROR_TOAST_MS : TOAST_MS)
  }, [dismiss])

  // useMemo returns the same object every render, so other files can put `toast` in hook dependencies.
  const toastActions = useMemo(() => ({
    success: (title, msg) => push('success', title, msg),
    error: (title, msg) => push('error', title, msg),
    info: (title, msg) => push('info', title, msg),
  }), [push])

  return (
    <ToastContext.Provider value={toastActions}>
      {children}
      <div className="toast-wrap" role="status" aria-live="polite">
        {toasts.map((toast) => (
          <div key={toast.id} className={`toast ${toast.type}`}>
            <div style={{ marginTop: 1 }}>{icons[toast.type]}</div>
            <div style={{ flex: 1, minWidth: 0 }}>
              <div className="t-title">{toast.title}</div>
              {toast.msg && <div className="t-msg">{toast.msg}</div>}
            </div>
            <button
              className="btn btn-ghost btn-icon btn-sm"
              onClick={() => dismiss(toast.id)}
              style={{ margin: -4 }}
              aria-label="Dismiss"
            >
              <X size={14} />
            </button>
          </div>
        ))}
      </div>
    </ToastContext.Provider>
  )
}

export function useToast() {
  return useContext(ToastContext)
}
