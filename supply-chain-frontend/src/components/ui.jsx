import { useEffect } from 'react'
import { X, Inbox, AlertTriangle, ChevronLeft, ChevronRight, Lock, CloudOff, RotateCw } from 'lucide-react'
import { roleLabel } from '../auth/roles.js'
import { errMsg } from '../api/client.js'

const MS_PER_DAY = 86400000

/** True when there is no usable number to show. */
function isMissingNumber(value) {
  return value == null || value === '' || isNaN(value)
}

/** Amount in rupees with two decimals; a dash when there is no value. */
export function money(value) {
  if (isMissingNumber(value)) return '—'
  return '₹' + Number(value).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

/** Number with Indian digit grouping; a dash when there is no value. */
export function num(value) {
  if (isMissingNumber(value)) return '—'
  return Number(value).toLocaleString('en-IN')
}

/** Percentage with the given number of decimals; a dash when there is no value. */
export function pct(value, digits = 0) {
  // Unlike money() and num(), an empty string gives 0% here.
  if (value == null || isNaN(value)) return '—'
  return `${Number(value).toFixed(digits)}%`
}

/** Date without the time. */
export function dt(value) {
  if (!value) return '—'
  // A plain date like "2026-11-20" is built from its parts: new Date() would read it as UTC midnight,
  // which is the day before in time zones behind UTC.
  let dateParts = null
  if (typeof value === 'string') {
    dateParts = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value)
  }
  let date
  if (dateParts) {
    const year = Number(dateParts[1])
    const month = Number(dateParts[2])
    const day = Number(dateParts[3])
    date = new Date(year, month - 1, day)
  } else {
    date = new Date(value)
  }
  if (isNaN(date.getTime())) return '—'
  return date.toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' })
}

/** Day, month and time (no year). */
export function dtTime(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (isNaN(date.getTime())) return '—'
  return date.toLocaleString('en-IN', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' })
}

/** First two letters in upper case, for the avatar circles. */
export function initials(name) {
  if (!name) return '?'
  return String(name).trim().slice(0, 2).toUpperCase()
}

/** Turns PENDING_APPROVAL into "Pending approval". */
export function humanize(value) {
  if (value == null || value === '') return '—'
  const text = String(value).replace(/_/g, ' ').toLowerCase()
  return text.charAt(0).toUpperCase() + text.slice(1)
}

/** yyyy-mm-dd for a date input, daysFromNow days from now. */
export function isoDate(daysFromNow = 0) {
  const date = new Date(Date.now() + daysFromNow * MS_PER_DAY)
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

export function Button({
  variant = 'default',
  size,
  // Renamed to Icon, because JSX needs a capital first letter for a component.
  icon: Icon,
  children,
  className = '',
  type = 'button',
  ...rest
}) {
  // "btn", plus the variant, the small size and any extra class that was passed in.
  const classes = ['btn']
  if (variant !== 'default') classes.push(`btn-${variant}`)
  if (size === 'sm') classes.push('btn-sm')
  if (className) classes.push(className)

  return (
    <button type={type} className={classes.join(' ')} {...rest}>
      {Icon && <Icon size={size === 'sm' ? 14 : 16} />}
      {children}
    </button>
  )
}

/** noBody leaves out the padded "card-body" box around the children (used for tables). */
export function Card({ title, actions, children, noBody, style }) {
  return (
    <div className="card" style={style}>
      {(title || actions) && (
        <div className="card-head">
          {typeof title === 'string' ? <h3>{title}</h3> : title}
          {actions}
        </div>
      )}
      {noBody ? children : <div className="card-body">{children}</div>}
    </div>
  )
}

const TINTS = {
  primary: { bg: 'var(--primary-soft)', fg: 'var(--primary)' },
  info: { bg: 'var(--info-soft)', fg: 'var(--info)' },
  success: { bg: 'var(--success-soft)', fg: 'var(--success)' },
  warning: { bg: 'var(--warning-soft)', fg: 'var(--warning)' },
  danger: { bg: 'var(--danger-soft)', fg: 'var(--danger)' },
}

export function Stat({ icon: Icon, tone = 'primary', label, value, foot }) {
  const tint = TINTS[tone] || TINTS.primary
  return (
    <div className="stat">
      {Icon && (
        <div className="stat-icon" style={{ background: tint.bg }}>
          <Icon size={20} color={tint.fg} />
        </div>
      )}
      <div className="stat-label">{label}</div>
      <div className="stat-value">{value}</div>
      {foot && <div className="stat-foot">{foot}</div>}
    </div>
  )
}

export function Badge({ tone = 'neutral', dot, children }) {
  return (
    <span className={`badge badge-${tone}`}>
      {dot && <span className="dot" />}
      {children}
    </span>
  )
}

// Badge tone per lower-case status. A status shared by several lists (like cancelled) is listed once.
const STATUS_TONE = {
  // orders
  placed: 'info', confirmed: 'primary', shipped: 'warning', delivered: 'success', cancelled: 'danger',
  // purchase orders
  draft: 'neutral', pending_approval: 'warning', approved: 'primary', sent: 'info',
  partially_received: 'warning', received: 'success',
  // transfers
  requested: 'info', in_transit: 'warning', completed: 'success',
  // shipments
  pending: 'warning', assigned: 'info', dispatched: 'primary', out_for_delivery: 'warning', failed: 'danger',
  // invoices
  issued: 'info', partially_paid: 'warning', paid: 'success', overdue: 'danger',
  // urgency
  critical: 'danger', high: 'warning', medium: 'info', low: 'neutral',
  // severity
  info: 'info', warning: 'warning',
  // active / inactive records
  active: 'success', inactive: 'neutral',
  // invoice types
  sales: 'primary', purchase: 'info',
}

export function StatusBadge({ status }) {
  const key = String(status || '').toLowerCase()
  const tone = STATUS_TONE[key] || 'neutral'
  return <Badge tone={tone} dot>{status ? humanize(status) : '—'}</Badge>
}

const ROLE_TONE = {
  ADMIN: 'primary', MANAGER: 'primary', PROCUREMENT_OFFICER: 'info', WAREHOUSE_STAFF: 'info',
  DELIVERY_AGENT: 'warning', FINANCE: 'success', SUPPLIER: 'neutral', CUSTOMER: 'neutral',
}

export function RoleBadge({ role }) {
  return <Badge tone={ROLE_TONE[role] || 'neutral'}>{roleLabel(role)}</Badge>
}

/** full: the field spans both columns of a form-grid. */
export function Field({ label, hint, children, full, error }) {
  return (
    <div className={`field ${full ? 'full' : ''}`}>
      {label && <label>{label} {hint && <span className="hint">{hint}</span>}</label>}
      {children}
      {error && <div className="field-error">{error}</div>}
    </div>
  )
}

export function Input(props) {
  return <input className="input" {...props} />
}

export function Textarea(props) {
  return <textarea className="textarea" {...props} />
}

export function Select({ children, ...props }) {
  return <select className="select" {...props}>{children}</select>
}

/** Calls onClose when Escape is pressed while the dialog is open. */
function useEscape(open, onClose) {
  useEffect(() => {
    if (!open) return undefined
    const onKeyDown = (event) => {
      if (event.key === 'Escape') onClose?.()
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [open, onClose])
}

/** A click on the overlay closes the dialog; a click inside the dialog must not reach the overlay. */
function stopPropagation(event) {
  event.stopPropagation()
}

export function Modal({ open, onClose, title, children, footer, size }) {
  useEscape(open, onClose)
  if (!open) return null
  return (
    <div className="overlay" onMouseDown={onClose}>
      <div
        className={`modal ${size === 'lg' ? 'lg' : ''}`}
        role="dialog"
        aria-modal="true"
        onMouseDown={stopPropagation}
      >
        <div className="modal-head">
          <h3>{title}</h3>
          <button className="btn btn-ghost btn-icon" onClick={onClose} aria-label="Close">
            <X size={18} />
          </button>
        </div>
        <div className="modal-body">{children}</div>
        {footer && <div className="modal-foot">{footer}</div>}
      </div>
    </div>
  )
}

/** Side panel sliding in from the right (history, stock, details). */
export function Drawer({ open, onClose, title, subtitle, children, footer }) {
  useEscape(open, onClose)
  if (!open) return null
  return (
    <div className="drawer-overlay" onMouseDown={onClose}>
      <aside className="drawer" role="dialog" aria-modal="true" onMouseDown={stopPropagation}>
        <div className="modal-head">
          {/* minWidth 0 keeps a long title from pushing the close button out. */}
          <div style={{ minWidth: 0 }}>
            <h3>{title}</h3>
            {subtitle && <div className="faint" style={{ fontSize: 12.5, marginTop: 2 }}>{subtitle}</div>}
          </div>
          <button className="btn btn-ghost btn-icon" onClick={onClose} aria-label="Close">
            <X size={18} />
          </button>
        </div>
        <div className="drawer-body">{children}</div>
        {footer && <div className="modal-foot">{footer}</div>}
      </aside>
    </div>
  )
}

export function ConfirmDialog({
  open,
  onClose,
  onConfirm,
  title,
  message,
  confirmText = 'Delete',
  busy,
}) {
  const footer = (
    <>
      <Button onClick={onClose} disabled={busy}>Cancel</Button>
      <Button variant="danger" onClick={onConfirm} disabled={busy}>
        {busy ? 'Working…' : confirmText}
      </Button>
    </>
  )
  const warningIconStyle = {
    width: 40,
    height: 40,
    borderRadius: 10,
    background: 'var(--danger-soft)',
    display: 'grid',
    placeItems: 'center',
    flexShrink: 0,
  }
  return (
    <Modal open={open} onClose={onClose} title={title || 'Are you sure?'} footer={footer}>
      <div className="row" style={{ gap: 14, alignItems: 'flex-start' }}>
        <div style={warningIconStyle}>
          <AlertTriangle size={20} color="var(--danger)" />
        </div>
        <p className="muted" style={{ margin: 0 }}>{message}</p>
      </div>
    </Modal>
  )
}

export function Loading({ label = 'Loading…' }) {
  return (
    <div className="loading-block">
      <div style={{ textAlign: 'center' }}>
        <div className="spinner" style={{ margin: '0 auto 12px' }} />
        <div className="faint">{label}</div>
      </div>
    </div>
  )
}

export function EmptyState({ icon: Icon = Inbox, title = 'Nothing here yet', message, action }) {
  return (
    <div className="empty">
      <div className="e-icon"><Icon size={24} /></div>
      <h4>{title}</h4>
      {/* pre-line keeps the line breaks that errMsg() adds for field errors. */}
      {message && (
        <p className="muted" style={{ maxWidth: 380, margin: '0 auto 14px', whiteSpace: 'pre-line' }}>
          {message}
        </p>
      )}
      {action}
    </div>
  )
}

/** Shown instead of an empty list when loading failed (so users don't mistake an outage for "no data"). */
export function LoadError({ error, onRetry, what = 'data' }) {
  return (
    <EmptyState
      icon={CloudOff}
      title={`Could not load ${what}`}
      message={errMsg(error)}
      action={onRetry && <Button icon={RotateCw} onClick={onRetry}>Retry</Button>}
    />
  )
}

export function NoAccess() {
  return (
    <Card>
      <EmptyState
        icon={Lock}
        title="Access restricted"
        message="Your role does not have access to this page."
      />
    </Card>
  )
}

/** columns: [{ label, num, width }]. num right-aligns the header only; rows add className="num" too. */
export function Table({ columns, children }) {
  return (
    <div className="table-wrap">
      <table className="tbl">
        <thead>
          <tr>
            {columns.map((column, index) => (
              <th
                key={index}
                className={column.num ? 'num' : ''}
                style={column.width ? { width: column.width } : undefined}
              >
                {column.label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>{children}</tbody>
      </table>
    </div>
  )
}

/** Server-side pager for Spring Page responses (0-based page index). */
export function Pager({ page, totalPages, totalElements, onPage, disabled }) {
  // A single page: show only the total, or nothing when the list is empty.
  if (!totalPages || totalPages <= 1) {
    if (!totalElements) return null
    return (
      <div className="pager">
        <span className="faint">{num(totalElements)} total</span>
      </div>
    )
  }

  const isFirstPage = page <= 0
  const isLastPage = page >= totalPages - 1
  return (
    <div className="pager">
      <span className="faint">{num(totalElements)} total · page {page + 1} of {totalPages}</span>
      <div className="row" style={{ gap: 6 }}>
        <Button
          size="sm"
          icon={ChevronLeft}
          disabled={disabled || isFirstPage}
          onClick={() => onPage(page - 1)}
        >
          Prev
        </Button>
        <Button size="sm" disabled={disabled || isLastPage} onClick={() => onPage(page + 1)}>
          Next <ChevronRight size={14} />
        </Button>
      </div>
    </div>
  )
}

export function ProgressBar({ value, max = 100 }) {
  // Filled part in percent, kept between 0 and 100.
  let percent = 0
  if (max) {
    percent = Math.max(0, Math.min(100, (Number(value) / Number(max)) * 100))
  }

  // Success colour below 70%, warning colour from 70%, danger colour from 90%.
  let color = 'var(--success)'
  if (percent >= 90) {
    color = 'var(--danger)'
  } else if (percent >= 70) {
    color = 'var(--warning)'
  }

  return (
    <div className="progress">
      <span style={{ width: `${percent}%`, background: color }} />
    </div>
  )
}

/** Label / value pair used in detail headers. */
export function KV({ label, children }) {
  return (
    <div>
      <div className="faint" style={{ fontSize: 12 }}>{label}</div>
      <div style={{ fontWeight: 600, marginTop: 2 }}>{children}</div>
    </div>
  )
}

/** Vertical timeline of tracking events [{status, location, description, recordedBy, timestamp}]. */
export function Timeline({ events }) {
  // Newest first. Sort a copy, because sort() changes the array it is called on.
  const sortedEvents = [...(events || [])]
  sortedEvents.sort((first, second) => new Date(second.timestamp) - new Date(first.timestamp))
  if (sortedEvents.length === 0) {
    return <p className="faint" style={{ fontSize: 13, margin: 0 }}>No tracking events yet.</p>
  }
  return (
    <ol className="timeline">
      {sortedEvents.map((entry, index) => (
        <li key={entry.id ?? index} className={index === 0 ? 'latest' : ''}>
          <span className="tl-dot" />
          <div className="row" style={{ justifyContent: 'space-between', gap: 10 }}>
            <StatusBadge status={entry.status} />
            <span className="faint" style={{ fontSize: 12 }}>{dtTime(entry.timestamp)}</span>
          </div>
          {(entry.location || entry.description) && (
            <div style={{ fontSize: 13, marginTop: 4 }}>
              {entry.location && <strong>{entry.location}</strong>}
              {entry.location && entry.description ? ' — ' : ''}
              {entry.description}
            </div>
          )}
          {entry.recordedBy && <div className="cell-sub">by {entry.recordedBy}</div>}
        </li>
      ))}
    </ol>
  )
}

export function SectionLabel({ children }) {
  return <div className="section-label">{children}</div>
}
