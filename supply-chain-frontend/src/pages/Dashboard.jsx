import { useEffect, useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import {
  Package, Boxes, ShoppingCart, TrendingUp, AlertTriangle, ArrowRight, IndianRupee, AlertOctagon,
  ClipboardList, Receipt, Route, Bell,
} from 'lucide-react'
import {
  ResponsiveContainer, BarChart, Bar, XAxis, YAxis, Tooltip, CartesianGrid,
  PieChart, Pie, Cell, Legend,
} from 'recharts'
import {
  Products, Inventory, Orders, Recommendations, PurchaseOrders, Invoices, Shipments, Notifications,
  errMsg, isForbidden, statusOf,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { ACCESS, AUTHZ } from '../auth/roles.js'
import {
  Card, Table, Loading, Badge, StatusBadge, EmptyState, Stat, money, num, dtTime, humanize,
} from '../components/ui.jsx'

const PALETTE = ['#4f46e5', '#0ea5e9', '#16a34a', '#f59e0b', '#dc2626', '#8b5cf6', '#14b8a6']
const STATUS_COLOR = {
  PLACED: '#0ea5e9',
  CONFIRMED: '#4f46e5',
  SHIPPED: '#f59e0b',
  DELIVERED: '#16a34a',
  CANCELLED: '#dc2626',
}
const ORDER_FLOW = ['PLACED', 'CONFIRMED', 'SHIPPED', 'DELIVERED', 'CANCELLED']
// Purchase order statuses that count as "open".
const PO_OPEN = ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'SENT', 'PARTIALLY_RECEIVED']

// One line in the "Low stock alerts" and "Recent notifications" lists.
const LIST_ROW_STYLE = {
  justifyContent: 'space-between',
  padding: '10px 20px',
  borderBottom: '1px solid var(--border)',
}
const NOTIFICATION_ROW_STYLE = { ...LIST_ROW_STYLE, alignItems: 'flex-start' }

// The backend usually sends a lowStock flag; without it the stock is compared with the reorder level.
function isLowStock(item) {
  if (typeof item.lowStock === 'boolean') return item.lowStock
  return (item.currentStock ?? 0) <= (item.reorderLevel ?? 0)
}

// The requests behind the dashboard, as { name: function that loads it }.
// Only what this role may call is included; each source is optional.
// The names are also used in the "data is unavailable" message, so they are kept as they are.
function dashboardSources(can, isCustomer) {
  const sources = {
    products: () => Products.list(0, 500),
    notifCount: () => Notifications.unreadCount(),
    notifs: () => Notifications.mine({ page: 0, size: 6 }),
  }
  if (can(ACCESS.orders)) {
    // Customers load their own orders, everyone else the first 200 orders.
    sources.orders = async () => {
      if (isCustomer) return Orders.my()
      const page = await Orders.list(0, 200)
      return page.items
    }
  }
  if (can(ACCESS.inventory)) {
    sources.inventory = () => Inventory.list()
  }
  if (can(ACCESS.recommendations)) {
    sources.reco = () => Recommendations.summary()
  }
  if (can(ACCESS.purchaseOrders)) {
    sources.po = () => PurchaseOrders.summary()
  }
  if (can(AUTHZ.FINANCE)) {
    sources.invoices = () => Invoices.summary()
  }
  if (can(AUTHZ.LOGISTICS)) {
    // Only the totals are shown, so one row per request is enough.
    sources.shipAll = () => Shipments.list({ page: 0, size: 1 })
    sources.shipPending = () => Shipments.list({ status: 'PENDING', page: 0, size: 1 })
  }
  return sources
}

// Total value of all orders that were not cancelled.
function totalOrderValue(orders) {
  let total = 0
  for (const order of orders) {
    if (order.status !== 'CANCELLED') {
      total += Number(order.totalAmount || 0)
    }
  }
  return total
}

// One bar per order status that has at least one order, in the order of the workflow.
function countOrdersByStatus(orders) {
  const bars = []
  for (const status of ORDER_FLOW) {
    const count = orders.filter((order) => order.status === status).length
    if (count > 0) {
      bars.push({ status, label: humanize(status), count })
    }
  }
  return bars
}

// The six categories with the most products, as [{ name, value }] for the pie chart.
function topCategories(products) {
  const countByCategory = {}
  for (const product of products) {
    const category = product.category || 'Uncategorized'
    countByCategory[category] = (countByCategory[category] || 0) + 1
  }
  const slices = Object.entries(countByCategory).map(([name, value]) => ({ name, value }))
  slices.sort((a, b) => b.value - a.value)
  return slices.slice(0, 6)
}

// The six newest orders (highest id first).
function newestOrders(orders) {
  const sorted = [...orders].sort((a, b) => (b.id ?? 0) - (a.id ?? 0))
  return sorted.slice(0, 6)
}

// Text under the "Open purchase orders" tile.
function purchaseOrderFoot(summary, counts) {
  const awaitingApproval = num(counts.PENDING_APPROVAL || 0)
  const openValue = money(summary.openValue ?? summary.totalOpenValue)
  return `${awaitingApproval} awaiting approval · ${openValue}`
}

export default function Dashboard() {
  const toast = useToast()
  const { can, hasRole, user, username } = useAuth()
  const isCustomer = hasRole('CUSTOMER') && !can(AUTHZ.STAFF)
  const [loading, setLoading] = useState(true)
  // What was loaded, by source name (see dashboardSources). A name is missing when the role
  // may not see that data or its request failed.
  const [data, setData] = useState({})

  // Load everything once, all requests at the same time.
  useEffect(() => {
    let alive = true
    const sources = dashboardSources(can, isCustomer)

    const loadAll = async () => {
      setLoading(true)
      const names = Object.keys(sources)
      const results = await Promise.allSettled(names.map((name) => sources[name]()))
      if (!alive) return
      const loaded = {}
      const failed = []
      results.forEach((result, index) => {
        const name = names[index]
        if (result.status === 'fulfilled') {
          loaded[name] = result.value
        } else if (!isForbidden(result.reason) && statusOf(result.reason) !== 401) {
          // 403 (not allowed) and 401 (session expired) are not reported here.
          failed.push(`${humanize(name)}: ${errMsg(result.reason)}`)
        }
      })
      if (failed.length) {
        toast.error('Some dashboard data is unavailable', failed.slice(0, 4).join('\n'))
      }
      setData(loaded)
      setLoading(false)
    }
    loadAll()

    return () => {
      alive = false
    }
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  const products = useMemo(() => data.products?.items || [], [data.products])
  const orders = useMemo(() => (Array.isArray(data.orders) ? data.orders : []), [data.orders])
  const inventory = useMemo(() => (Array.isArray(data.inventory) ? data.inventory : []), [data.inventory])
  const lowStock = useMemo(() => inventory.filter(isLowStock), [inventory])
  const revenue = useMemo(() => totalOrderValue(orders), [orders])
  const ordersByStatus = useMemo(() => countOrdersByStatus(orders), [orders])
  const byCategory = useMemo(() => topCategories(products), [products])
  const recentOrders = useMemo(() => newestOrders(orders), [orders])

  // The purchase order summary may carry its counts under different names.
  const poCounts = data.po?.countsByStatus || data.po?.byStatus || data.po || {}
  let openPoCount = 0
  for (const status of PO_OPEN) {
    openPoCount += Number(poCounts[status]) || 0
  }
  const deliveredCount = orders.filter((order) => order.status === 'DELIVERED').length

  if (loading) return <Loading label="Loading dashboard…" />

  const hasOrders = 'orders' in data
  const hasInventory = 'inventory' in data

  const renderOrdersByStatus = () => {
    let chart
    if (ordersByStatus.length === 0) {
      chart = <EmptyState title="No orders yet" />
    } else {
      chart = (
        <ResponsiveContainer width="100%" height={260}>
          <BarChart data={ordersByStatus} margin={{ top: 6, right: 8, left: -18, bottom: 0 }}>
            <CartesianGrid strokeDasharray="3 3" vertical={false} stroke="var(--border)" />
            <XAxis
              dataKey="label"
              tick={{ fontSize: 12, fill: 'var(--text-muted)' }}
              axisLine={false}
              tickLine={false}
            />
            <YAxis
              allowDecimals={false}
              tick={{ fontSize: 12, fill: 'var(--text-muted)' }}
              axisLine={false}
              tickLine={false}
            />
            <Tooltip
              cursor={{ fill: 'rgba(79,70,229,.06)' }}
              contentStyle={{ borderRadius: 10, border: '1px solid var(--border)', fontSize: 13 }}
            />
            <Bar dataKey="count" radius={[6, 6, 0, 0]} maxBarSize={54}>
              {ordersByStatus.map((bar, index) => (
                <Cell key={index} fill={STATUS_COLOR[bar.status] || PALETTE[index % PALETTE.length]} />
              ))}
            </Bar>
          </BarChart>
        </ResponsiveContainer>
      )
    }
    return <Card title={isCustomer ? 'My orders by status' : 'Orders by status'}>{chart}</Card>
  }

  const renderProductsByCategory = () => {
    let chart
    if (byCategory.length === 0) {
      chart = <EmptyState title="No products" />
    } else {
      chart = (
        <ResponsiveContainer width="100%" height={260}>
          <PieChart>
            <Pie
              data={byCategory}
              dataKey="value"
              nameKey="name"
              cx="50%"
              cy="50%"
              innerRadius={52}
              outerRadius={86}
              paddingAngle={2}
            >
              {byCategory.map((slice, index) => (
                <Cell key={index} fill={PALETTE[index % PALETTE.length]} />
              ))}
            </Pie>
            <Legend iconType="circle" wrapperStyle={{ fontSize: 12 }} />
            <Tooltip contentStyle={{ borderRadius: 10, border: '1px solid var(--border)', fontSize: 13 }} />
          </PieChart>
        </ResponsiveContainer>
      )
    }
    return <Card title="Products by category">{chart}</Card>
  }

  const renderRecentOrders = () => {
    // Customers only see their own orders, so the customer column is left out for them.
    const columns = [{ label: 'Order' }]
    if (!isCustomer) {
      columns.push({ label: 'Customer' })
    }
    columns.push({ label: 'Total', num: true }, { label: 'Status' }, { label: 'Date' })

    let body
    if (recentOrders.length === 0) {
      body = <EmptyState icon={ShoppingCart} title="No orders yet" />
    } else {
      body = (
        <Table columns={columns}>
          {recentOrders.map((order) => (
            <tr key={order.id}>
              <td className="cell-strong">#{order.id}</td>
              {!isCustomer && <td>{order.customerid || '—'}</td>}
              <td className="num mono">{money(order.totalAmount)}</td>
              <td><StatusBadge status={order.status} /></td>
              <td className="faint" style={{ fontSize: 12.5 }}>{dtTime(order.orderDate)}</td>
            </tr>
          ))}
        </Table>
      )
    }

    const viewAll = (
      <Link to="/orders" className="btn btn-ghost btn-sm">
        View all <ArrowRight size={14} />
      </Link>
    )
    return (
      <Card title={isCustomer ? 'My recent orders' : 'Recent orders'} actions={viewAll} noBody>
        {body}
      </Card>
    )
  }

  const renderLowStock = () => {
    const title = (
      <div className="row" style={{ gap: 8 }}>
        <AlertTriangle size={16} color="var(--danger)" />
        <h3>Low stock alerts</h3>
      </div>
    )
    const actions = can(ACCESS.recommendations) && (
      <Link to="/recommendations" className="btn btn-ghost btn-sm">
        Recommendations <ArrowRight size={14} />
      </Link>
    )

    let body
    if (lowStock.length === 0) {
      body = (
        <EmptyState
          icon={TrendingUp}
          title="Stock levels healthy"
          message="No items are at or below their reorder level."
        />
      )
    } else {
      body = (
        <div style={{ padding: '6px 0' }}>
          {lowStock.slice(0, 7).map((item) => (
            <div key={item.productId} className="row" style={LIST_ROW_STYLE}>
              <div>
                <div className="cell-strong">{item.productName || `#${item.productId}`}</div>
                <div className="cell-sub">Reorder at {num(item.reorderLevel)}</div>
              </div>
              <Badge tone="danger" dot>{num(item.currentStock)} left</Badge>
            </div>
          ))}
        </div>
      )
    }
    return <Card title={title} actions={actions} noBody>{body}</Card>
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Welcome back, {user?.fullName || username}</h2>
          <p>Here is what is happening across your supply chain today.</p>
        </div>
      </div>

      <div className="stat-grid">
        <Stat
          icon={Package}
          tone="primary"
          label="Products"
          value={num(data.products?.totalElements ?? products.length)}
          foot={`${byCategory.length} categories`}
        />
        {hasInventory && (
          <Stat
            icon={Boxes}
            tone="info"
            label="Inventory items"
            value={num(inventory.length)}
            foot={`${lowStock.length} low on stock`}
          />
        )}
        {hasOrders && (
          <Stat
            icon={ShoppingCart}
            tone="success"
            label={isCustomer ? 'My orders' : 'Orders'}
            value={num(orders.length)}
            foot={`${deliveredCount} delivered`}
          />
        )}
        {hasOrders && (
          <Stat
            icon={IndianRupee}
            tone="warning"
            label={isCustomer ? 'Total spent' : 'Order value'}
            value={money(revenue)}
            foot="excluding cancelled"
          />
        )}
        {data.reco && (
          <Stat
            icon={AlertOctagon}
            tone="danger"
            label="Restock needed"
            value={num(data.reco.total)}
            foot={`${num(data.reco.critical)} critical · ${num(data.reco.high)} high`}
          />
        )}
        {data.po && (
          <Stat
            icon={ClipboardList}
            tone="primary"
            label="Open purchase orders"
            value={num(openPoCount)}
            foot={purchaseOrderFoot(data.po, poCounts)}
          />
        )}
        {data.invoices && (
          <Stat
            icon={Receipt}
            tone="warning"
            label="Outstanding receivables"
            value={money(data.invoices.totalOutstanding)}
            foot={`${num(data.invoices.overdueCount)} overdue`}
          />
        )}
        {data.shipAll && (
          <Stat
            icon={Route}
            tone="info"
            label="Shipments"
            value={num(data.shipAll.totalElements)}
            foot={`${num(data.shipPending?.totalElements ?? 0)} awaiting assignment`}
          />
        )}
        {'notifCount' in data && (
          <Stat
            icon={Bell}
            tone="danger"
            label="Unread notifications"
            value={num(data.notifCount)}
            foot={<Link to="/notifications" style={{ color: 'var(--primary)' }}>Open inbox →</Link>}
          />
        )}
      </div>

      <div className="chart-grid">
        {hasOrders ? renderOrdersByStatus() : <RecentNotifications notifications={data.notifs?.items} />}
        {renderProductsByCategory()}
      </div>

      {hasOrders && (
        <div className="chart-grid" style={{ marginTop: 16 }}>
          {renderRecentOrders()}
          {hasInventory ? renderLowStock() : <RecentNotifications notifications={data.notifs?.items} />}
        </div>
      )}
    </>
  )
}

// Card with the newest notifications. It fills the place of a card the role has no data for.
function RecentNotifications({ notifications }) {
  const title = (
    <div className="row" style={{ gap: 8 }}>
      <Bell size={16} color="var(--primary)" />
      <h3>Recent notifications</h3>
    </div>
  )
  const viewAll = (
    <Link to="/notifications" className="btn btn-ghost btn-sm">
      View all <ArrowRight size={14} />
    </Link>
  )

  let body
  if (!notifications?.length) {
    body = (
      <EmptyState
        icon={Bell}
        title="No notifications"
        message="Updates about your orders, shipments and invoices appear here."
      />
    )
  } else {
    body = (
      <div style={{ padding: '6px 0' }}>
        {notifications.map((notification) => (
          <div key={notification.id} className="row" style={NOTIFICATION_ROW_STYLE}>
            <div style={{ minWidth: 0 }}>
              <div className="cell-strong">{notification.title || humanize(notification.type)}</div>
              {notification.message && (
                <div className="cell-sub" style={{ color: 'var(--text-muted)' }}>
                  {notification.message}
                </div>
              )}
              <div className="cell-sub">{dtTime(notification.createdAt)}</div>
            </div>
            <StatusBadge status={notification.severity} />
          </div>
        ))}
      </div>
    )
  }
  return <Card title={title} actions={viewAll} noBody>{body}</Card>
}
