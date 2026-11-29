import { useState } from 'react'
import {
  Bell, CheckCheck, Check, Trash2, RefreshCw, Megaphone, Mail, MessageSquare, MonitorSmartphone,
} from 'lucide-react'
import { Notifications as Api, notifyNotificationsChanged, errMsg, msgOf } from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ, ROLES, roleLabel } from '../auth/roles.js'
import { useClampPage, useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea, Select, Pager,
  Loading, EmptyState, LoadError, Badge, StatusBadge, dtTime, humanize,
} from '../components/ui.jsx'

const TYPES = ['LOW_STOCK', 'ORDER', 'SHIPMENT', 'PROCUREMENT', 'WAREHOUSE', 'BILLING', 'PRODUCT', 'SYSTEM']
const SEVERITIES = ['INFO', 'WARNING', 'CRITICAL']
const CHANNELS = ['IN_APP', 'EMAIL', 'SMS']
const PAGE_SIZE = 20
const CHANNEL_ICON = { IN_APP: MonitorSmartphone, EMAIL: Mail, SMS: MessageSquare }

// The "Send notification" form as it looks when the dialog opens.
const EMPTY_COMPOSE_FORM = {
  target: 'ROLE',
  role: 'MANAGER',
  user: '',
  channel: 'IN_APP',
  type: 'SYSTEM',
  severity: 'INFO',
  title: '',
  message: '',
}

// "ROLE:MANAGER" -> "Role · Manager"; a username is shown as it is.
function recipientLabel(recipient) {
  if (recipient?.startsWith('ROLE:')) {
    return `Role · ${roleLabel(recipient.slice(5))}`
  }
  return recipient || '—'
}

export default function Notifications() {
  const toast = useToast()
  const { can } = useAuth()
  const isManagement = can(AUTHZ.MANAGEMENT)
  const [tab, setTab] = useState('mine') // 'mine' or 'all'
  const [unreadOnly, setUnreadOnly] = useState(false)
  const [typeFilter, setTypeFilter] = useState('')
  const [severityFilter, setSeverityFilter] = useState('')
  const [page, setPage] = useState(0)
  const [busy, setBusy] = useState(false)
  const [composeForm, setComposeForm] = useState(null) // null = dialog closed
  const [notificationToDelete, setNotificationToDelete] = useState(null)

  // "My notifications" and "All" (management only) come from different endpoints.
  const loadPage = () => {
    if (tab === 'mine') {
      return Api.mine({ unreadOnly, page, size: PAGE_SIZE })
    }
    return Api.all({ type: typeFilter, severity: severityFilter, page, size: PAGE_SIZE })
  }
  const { data, loading, error, reload, setData } = useLoader(
    loadPage,
    [tab, unreadOnly, typeFilter, severityFilter, page],
    { onError: (err) => toast.error('Failed to load notifications', errMsg(err)) },
  )
  useClampPage(data, page, setPage)
  const items = data?.items || []

  // Changing the tab or a filter always goes back to the first page.
  const switchTab = (newTab) => {
    setTab(newTab)
    setPage(0)
  }
  const changeUnreadOnly = (event) => {
    setUnreadOnly(event.target.checked)
    setPage(0)
  }
  const changeTypeFilter = (event) => {
    setTypeFilter(event.target.value)
    setPage(0)
  }
  const changeSeverityFilter = (event) => {
    setSeverityFilter(event.target.value)
    setPage(0)
  }

  const markRead = async (notification) => {
    try {
      await Api.markRead(notification.id)
      if (unreadOnly) {
        // The row no longer belongs in the "unread only" list, so load the list again.
        reload()
      } else {
        // Mark the row as read where it is, without loading the list again.
        setData((current) => ({
          ...current,
          items: current.items.map((item) => {
            if (item.id !== notification.id) return item
            return { ...item, read: true, readAt: new Date().toISOString() }
          }),
        }))
      }
      notifyNotificationsChanged()
    } catch (err) {
      toast.error('Could not mark as read', errMsg(err))
    }
  }

  const markAll = async () => {
    setBusy(true)
    try {
      const response = await Api.markAllRead()
      toast.success('All caught up', msgOf(response))
      reload()
      notifyNotificationsChanged()
    } catch (err) {
      toast.error('Could not mark all as read', errMsg(err))
    } finally {
      setBusy(false)
    }
  }

  const doDelete = async () => {
    setBusy(true)
    try {
      await Api.remove(notificationToDelete.id)
      toast.success('Notification deleted')
      setNotificationToDelete(null)
      reload()
      notifyNotificationsChanged()
    } catch (err) {
      toast.error('Delete failed', errMsg(err))
    } finally {
      setBusy(false)
    }
  }

  const openCompose = () => setComposeForm({ ...EMPTY_COMPOSE_FORM })
  const closeCompose = () => setComposeForm(null)
  const setComposeField = (name, value) => setComposeForm({ ...composeForm, [name]: value })

  const send = async () => {
    const form = composeForm
    // A whole role is addressed as "ROLE:<role>", a single user by username.
    let recipient
    if (form.target === 'ROLE') {
      recipient = `ROLE:${form.role}`
    } else {
      recipient = form.user.trim()
    }
    if (!recipient) {
      toast.error('Recipient is required')
      return
    }
    if (!form.title.trim() || !form.message.trim()) {
      toast.error('Title and message are required')
      return
    }
    setBusy(true)
    try {
      await Api.create({
        recipient,
        channel: form.channel,
        type: form.type,
        severity: form.severity,
        title: form.title.trim(),
        message: form.message.trim(),
      })
      toast.success('Notification sent', recipientLabel(recipient))
      setComposeForm(null)
      reload()
      notifyNotificationsChanged()
    } catch (err) {
      toast.error('Send failed', errMsg(err))
    } finally {
      setBusy(false)
    }
  }

  const renderRow = (notification) => {
    const ChannelIcon = CHANNEL_ICON[notification.channel] || Bell
    // The number of the linked record, e.g. "#12"; empty when there is none.
    const referenceNumber = notification.referenceId != null ? `#${notification.referenceId}` : ''
    return (
      <tr key={notification.id} className={`notif-row ${notification.read ? '' : 'unread'}`}>
        <td>
          <div className="cell-strong">{notification.title || humanize(notification.type)}</div>
          {notification.message && (
            <div style={{ fontSize: 13, color: 'var(--text-muted)', marginTop: 2 }}>
              {notification.message}
            </div>
          )}
          {notification.referenceType && (
            <div className="cell-sub">{humanize(notification.referenceType)} {referenceNumber}</div>
          )}
        </td>
        <td><Badge tone="neutral">{humanize(notification.type)}</Badge></td>
        <td><StatusBadge status={notification.severity} /></td>
        {tab === 'all' && (
          <td style={{ fontSize: 12.5 }}>
            <span className="row" style={{ gap: 5 }}>
              <ChannelIcon size={13} />
              {recipientLabel(notification.recipient)}
            </span>
          </td>
        )}
        <td className="faint" style={{ fontSize: 12.5 }}>
          {dtTime(notification.createdAt)}
          {notification.read && notification.readAt && (
            <div className="cell-sub">read {dtTime(notification.readAt)}</div>
          )}
        </td>
        <td>
          <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
            {tab === 'mine' && !notification.read && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title="Mark as read"
                onClick={() => markRead(notification)}
              >
                <Check size={15} />
              </Button>
            )}
            {tab === 'all' && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title="Delete"
                onClick={() => setNotificationToDelete(notification)}
                style={{ color: 'var(--danger)' }}
              >
                <Trash2 size={15} />
              </Button>
            )}
          </div>
        </td>
      </tr>
    )
  }

  const renderList = () => {
    if (loading && (!data || error)) {
      return <Loading label="Loading notifications…" />
    }
    if (error) {
      return <LoadError error={error} onRetry={reload} what="notifications" />
    }
    if (items.length === 0) {
      return (
        <EmptyState
          icon={Bell}
          title={unreadOnly ? 'No unread notifications' : 'No notifications'}
          message="Stock alerts, order, shipment, procurement and billing updates appear here."
        />
      )
    }

    // The recipient column is only shown on the "All" tab.
    const columns = [{ label: 'Notification' }, { label: 'Type' }, { label: 'Severity' }]
    if (tab === 'all') {
      columns.push({ label: 'Recipient' })
    }
    columns.push({ label: 'Received' }, { label: '', width: 80 })

    return (
      <>
        <Table columns={columns}>
          {items.map((notification) => renderRow(notification))}
        </Table>
        <Pager
          page={page}
          totalPages={data.totalPages}
          totalElements={data.totalElements}
          onPage={setPage}
          disabled={loading}
        />
      </>
    )
  }

  const renderComposeForm = () => (
    <div className="form-grid">
      <Field label="Recipient">
        <Select value={composeForm.target} onChange={(e) => setComposeField('target', e.target.value)}>
          <option value="ROLE">Everyone with a role</option>
          <option value="USER">A specific user</option>
        </Select>
      </Field>
      {composeForm.target === 'ROLE' ? (
        <Field label="Role">
          <Select value={composeForm.role} onChange={(e) => setComposeField('role', e.target.value)}>
            {ROLES.map((role) => <option key={role} value={role}>{roleLabel(role)}</option>)}
          </Select>
        </Field>
      ) : (
        <Field label="Username">
          <Input
            value={composeForm.user}
            placeholder="customer"
            onChange={(e) => setComposeField('user', e.target.value)}
          />
        </Field>
      )}
      <Field label="Type">
        <Select value={composeForm.type} onChange={(e) => setComposeField('type', e.target.value)}>
          {TYPES.map((type) => <option key={type} value={type}>{humanize(type)}</option>)}
        </Select>
      </Field>
      <Field label="Severity">
        <Select value={composeForm.severity} onChange={(e) => setComposeField('severity', e.target.value)}>
          {SEVERITIES.map((severity) => (
            <option key={severity} value={severity}>{humanize(severity)}</option>
          ))}
        </Select>
      </Field>
      <Field label="Channel">
        <Select value={composeForm.channel} onChange={(e) => setComposeField('channel', e.target.value)}>
          {CHANNELS.map((channel) => (
            <option key={channel} value={channel}>{humanize(channel)}</option>
          ))}
        </Select>
      </Field>
      <Field label="Title">
        <Input value={composeForm.title} onChange={(e) => setComposeField('title', e.target.value)} />
      </Field>
      <Field label="Message" full>
        <Textarea
          value={composeForm.message}
          onChange={(e) => setComposeField('message', e.target.value)}
        />
      </Field>
    </div>
  )

  const composeFooter = (
    <>
      <Button onClick={closeCompose} disabled={busy}>Cancel</Button>
      <Button variant="primary" icon={Megaphone} onClick={send} disabled={busy}>
        {busy ? 'Sending…' : 'Send'}
      </Button>
    </>
  )

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Notifications</h2>
          <p>
            {tab === 'mine' ? 'Messages for you and your role' : 'All notifications across the platform'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={reload} disabled={loading}>Refresh</Button>
          {tab === 'mine' && (
            <Button icon={CheckCheck} onClick={markAll} disabled={busy}>Mark all read</Button>
          )}
          {isManagement && (
            <Button variant="primary" icon={Megaphone} onClick={openCompose}>Send notification</Button>
          )}
        </div>
      </div>

      {isManagement && (
        <div className="tabs" style={{ maxWidth: 340, marginBottom: 18 }}>
          <button className={tab === 'mine' ? 'active' : ''} onClick={() => switchTab('mine')}>
            My notifications
          </button>
          <button className={tab === 'all' ? 'active' : ''} onClick={() => switchTab('all')}>All</button>
        </div>
      )}

      <div className="toolbar">
        {tab === 'mine' ? (
          <label className="row" style={{ gap: 6, fontSize: 13, cursor: 'pointer' }}>
            <input type="checkbox" checked={unreadOnly} onChange={changeUnreadOnly} /> Unread only
          </label>
        ) : (
          <>
            <Select value={typeFilter} onChange={changeTypeFilter} style={{ maxWidth: 180 }}>
              <option value="">All types</option>
              {TYPES.map((type) => <option key={type} value={type}>{humanize(type)}</option>)}
            </Select>
            <Select value={severityFilter} onChange={changeSeverityFilter} style={{ maxWidth: 160 }}>
              <option value="">All severities</option>
              {SEVERITIES.map((severity) => (
                <option key={severity} value={severity}>{humanize(severity)}</option>
              ))}
            </Select>
          </>
        )}
      </div>

      <Card noBody>{renderList()}</Card>

      <Modal
        open={!!composeForm}
        onClose={closeCompose}
        size="lg"
        title="Send notification"
        footer={composeFooter}
      >
        {composeForm && renderComposeForm()}
      </Modal>

      <ConfirmDialog
        open={!!notificationToDelete}
        onClose={() => setNotificationToDelete(null)}
        onConfirm={doDelete}
        busy={busy}
        title="Delete notification"
        message={`Delete "${notificationToDelete?.title || 'this notification'}"?`}
      />
    </>
  )
}
