import { useCallback, useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { Bell, CheckCheck } from 'lucide-react'
import {
  Notifications as Api, NOTIFICATIONS_CHANGED, notifyNotificationsChanged, errMsg,
} from '../api/client.js'
import { useToast } from './Toast.jsx'
import { StatusBadge, dtTime } from './ui.jsx'

const POLL_MS = 30000

export default function NotificationBell() {
  const toast = useToast()
  const [count, setCount] = useState(0)
  const [unavailable, setUnavailable] = useState(false)
  const [open, setOpen] = useState(false)
  const [items, setItems] = useState(null) // null = not loaded yet
  const wrapRef = useRef(null)

  const refreshCount = useCallback(async () => {
    try {
      const unread = await Api.unreadCount()
      setCount(unread)
      setUnavailable(false)
    } catch {
      // Best effort: the badge just goes quiet while notification-service is unreachable.
      setUnavailable(true)
    }
  }, [])

  // Poll every 30s (skipped while the tab is hidden), refresh on demand and when the tab regains focus.
  useEffect(() => {
    const refreshIfVisible = () => {
      if (!document.hidden) refreshCount()
    }
    refreshCount()
    const timer = setInterval(refreshIfVisible, POLL_MS)
    window.addEventListener(NOTIFICATIONS_CHANGED, refreshCount)
    document.addEventListener('visibilitychange', refreshIfVisible)
    return () => {
      clearInterval(timer)
      window.removeEventListener(NOTIFICATIONS_CHANGED, refreshCount)
      document.removeEventListener('visibilitychange', refreshIfVisible)
    }
  }, [refreshCount])

  // Loads the six newest notifications for the popup.
  const loadLatest = useCallback(async () => {
    try {
      const page = await Api.mine({ page: 0, size: 6 })
      setItems(page.items)
    } catch (error) {
      setItems([])
      toast.error('Could not load notifications', errMsg(error))
    }
  }, [toast])

  // While the popup is open: load its content and close it on a click outside.
  useEffect(() => {
    if (!open) return undefined
    loadLatest()
    refreshCount()
    const closeOnOutsideClick = (event) => {
      if (wrapRef.current && !wrapRef.current.contains(event.target)) setOpen(false)
    }
    document.addEventListener('mousedown', closeOnOutsideClick)
    return () => document.removeEventListener('mousedown', closeOnOutsideClick)
  }, [open, loadLatest, refreshCount])

  const markRead = async (notification) => {
    if (notification.read) return
    try {
      await Api.markRead(notification.id)
      setItems((list) => list?.map((item) => {
        if (item.id === notification.id) return { ...item, read: true }
        return item
      }))
      notifyNotificationsChanged()
    } catch (error) {
      toast.error('Could not mark as read', errMsg(error))
    }
  }

  const markAll = async () => {
    try {
      await Api.markAllRead()
      setItems((list) => list?.map((item) => ({ ...item, read: true })))
      notifyNotificationsChanged()
    } catch (error) {
      toast.error('Could not mark all as read', errMsg(error))
    }
  }

  let bellTitle = 'Notifications unavailable'
  if (!unavailable) {
    bellTitle = `${count} unread notification${count === 1 ? '' : 's'}`
  }

  const renderItems = () => {
    if (items == null) {
      return <div className="faint" style={{ padding: 18, textAlign: 'center' }}>Loading…</div>
    }
    if (items.length === 0) {
      return <div className="faint" style={{ padding: 18, textAlign: 'center' }}>You're all caught up.</div>
    }
    return items.map((item) => (
      <button
        key={item.id}
        className={`notif-item ${item.read ? '' : 'unread'}`}
        onClick={() => markRead(item)}
      >
        <div className="row" style={{ justifyContent: 'space-between', gap: 8 }}>
          <span className="cell-strong" style={{ fontSize: 13 }}>{item.title || item.type}</span>
          <StatusBadge status={item.severity} />
        </div>
        {item.message && <div className="notif-msg">{item.message}</div>}
        <div className="cell-sub">{dtTime(item.createdAt)}</div>
      </button>
    ))
  }

  return (
    <div className="bell-wrap" ref={wrapRef}>
      <button
        className="btn btn-ghost btn-icon bell-btn"
        onClick={() => setOpen((isOpen) => !isOpen)}
        title={bellTitle}
        aria-label="Notifications"
      >
        <Bell size={19} />
        {count > 0 && <span className="bell-count">{count > 99 ? '99+' : count}</span>}
      </button>
      {open && (
        <div className="bell-pop">
          <div className="bell-head">
            <strong>Notifications</strong>
            <button className="btn btn-ghost btn-sm" onClick={markAll} disabled={count === 0}>
              <CheckCheck size={14} /> Mark all read
            </button>
          </div>
          <div className="bell-list">{renderItems()}</div>
          <Link to="/notifications" className="bell-foot" onClick={() => setOpen(false)}>
            View all notifications
          </Link>
        </div>
      )}
    </div>
  )
}
