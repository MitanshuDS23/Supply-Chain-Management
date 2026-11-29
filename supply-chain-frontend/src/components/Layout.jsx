import { useState } from 'react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import {
  LayoutDashboard, Package, Truck, ShoppingCart, Sparkles, Users as UsersIcon,
  LogOut, Boxes, ClipboardList, Building2, Route, Receipt, Bell,
} from 'lucide-react'
import { useAuth } from '../context/AuthContext.jsx'
import { ACCESS, roleLabel } from '../auth/roles.js'
import { initials } from './ui.jsx'
import NotificationBell from './NotificationBell.jsx'
import AccountModal from './AccountModal.jsx'

// The side menu, top to bottom. An entry with `section` is a heading, the others are links.
// `access` mirrors the read rule of each page's endpoints (see auth/roles.js).
const NAV = [
  { section: 'Overview' },
  { to: '/', label: 'Dashboard', icon: LayoutDashboard, end: true, access: ACCESS.dashboard },
  { to: '/notifications', label: 'Notifications', icon: Bell, access: ACCESS.notifications },
  { section: 'Catalog' },
  { to: '/products', label: 'Products', icon: Package, access: ACCESS.products },
  { to: '/suppliers', label: 'Suppliers', icon: Truck, access: ACCESS.suppliers },
  { section: 'Operations' },
  { to: '/orders', label: 'Orders', customerLabel: 'My orders', icon: ShoppingCart, access: ACCESS.orders },
  { to: '/inventory', label: 'Inventory', icon: Boxes, access: ACCESS.inventory },
  { to: '/warehouses', label: 'Warehouses', icon: Building2, access: ACCESS.warehouses },
  {
    to: '/shipments', label: 'Shipments', customerLabel: 'Track shipments', icon: Route,
    access: ACCESS.shipments,
  },
  { to: '/purchase-orders', label: 'Purchase orders', icon: ClipboardList, access: ACCESS.purchaseOrders },
  { to: '/recommendations', label: 'Recommendations', icon: Sparkles, access: ACCESS.recommendations },
  { section: 'Finance' },
  { to: '/invoices', label: 'Invoices', icon: Receipt, access: ACCESS.invoices },
  { section: 'Administration' },
  { to: '/users', label: 'Users', icon: UsersIcon, access: ACCESS.users },
]

// Page path -> [title, subtitle] shown in the top bar.
const TITLES = {
  '/': ['Dashboard', 'Real-time overview of your supply chain'],
  '/products': ['Products', 'Browse and manage the product catalog'],
  '/suppliers': ['Suppliers', 'Manage suppliers and their ratings'],
  '/inventory': ['Inventory', 'Track stock levels and movements'],
  '/orders': ['Orders', 'Place, track and fulfil orders'],
  '/recommendations': ['Recommendations', 'Restocking suggestions from stock levels and sales'],
  '/purchase-orders': ['Purchase orders', 'Raise, approve and receive supplier orders'],
  '/warehouses': ['Warehouses', 'Sites, stock per warehouse and transfers'],
  '/shipments': ['Shipments', 'Dispatch, track and deliver shipments'],
  '/invoices': ['Invoices', 'Billing, payments and receivables'],
  '/notifications': ['Notifications', 'Alerts and updates for you and your role'],
  '/users': ['Users', 'Manage user accounts and access'],
}

/** Nav entries the current roles may see, with empty sections dropped. */
function visibleNav(can, isCustomer) {
  const visible = []
  // A heading is only added once one of the links below it turns out to be visible.
  let pendingSection = null
  for (const item of NAV) {
    if (item.section) {
      pendingSection = item
      continue
    }
    if (!can(item.access)) continue
    if (pendingSection) {
      visible.push(pendingSection)
      pendingSection = null
    }
    if (isCustomer && item.customerLabel) {
      visible.push({ ...item, label: item.customerLabel })
    } else {
      visible.push(item)
    }
  }
  return visible
}

// [title, subtitle] for the top bar. Customers get their own wording on two pages.
function pageHeading(pathname, isCustomer) {
  if (isCustomer && pathname === '/orders') {
    return ['My orders', 'Place orders and follow their progress']
  }
  if (isCustomer && pathname === '/shipments') {
    return ['Track shipments', 'Follow your deliveries by tracking number']
  }
  return TITLES[pathname] || ['SupplyChain', '']
}

export default function Layout() {
  const { user, username, roles, primaryRole, can, hasRole, logout } = useAuth()
  const navigate = useNavigate()
  const { pathname } = useLocation()
  const [accountOpen, setAccountOpen] = useState(false)
  const isCustomer = hasRole('CUSTOMER') && !can(ACCESS.recommendations)
  const [title, subtitle] = pageHeading(pathname, isCustomer)

  const displayName = user?.fullName || username || 'User'
  let roleText = roleLabel(primaryRole)
  if (roles.length > 1) {
    roleText = roles.map((role) => roleLabel(role)).join(', ')
  }

  const doLogout = () => {
    logout()
    navigate('/login', { replace: true })
  }

  // One entry of the side menu: a section heading or a link.
  const renderNavItem = (item, index) => {
    if (item.section) {
      return <div className="nav-section" key={`s${index}`}>{item.section}</div>
    }
    const Icon = item.icon
    return (
      <NavLink key={item.to} to={item.to} end={item.end} title={item.label}>
        <Icon size={18} />
        <span>{item.label}</span>
      </NavLink>
    )
  }

  return (
    <div className="app">
      <aside className="sidebar">
        <div className="brand">
          <div className="logo"><Boxes size={19} /></div>
          <span>SupplyChain<small>Management Console</small></span>
        </div>
        <nav className="nav">
          {visibleNav(can, isCustomer).map((item, index) => renderNavItem(item, index))}
        </nav>
        <div className="sidebar-foot">
          <div className="user-chip">
            <div className="avatar">{initials(displayName)}</div>
            <div className="u-meta" style={{ flex: 1, minWidth: 0 }}>
              <div
                className="u-name"
                style={{ whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}
              >
                {displayName}
              </div>
              <div className="u-role">{roleText}</div>
            </div>
            <button
              className="btn btn-ghost btn-icon"
              title="Sign out"
              onClick={doLogout}
              style={{ color: 'var(--text-faint)' }}
            >
              <LogOut size={17} />
            </button>
          </div>
        </div>
      </aside>

      <div className="main">
        <header className="topbar">
          <div style={{ minWidth: 0 }}>
            <h1>{title}</h1>
            {subtitle && <div className="sub">{subtitle}</div>}
          </div>
          <div className="row" style={{ gap: 6 }}>
            <NotificationBell />
            <button className="top-user" onClick={() => setAccountOpen(true)} title="My account">
              <div className="avatar" style={{ width: 34, height: 34 }}>{initials(displayName)}</div>
              <div className="tu-meta">
                <div className="tu-name">{displayName}</div>
                <div className="tu-role">@{username} · {roleText}</div>
              </div>
            </button>
            <button className="btn btn-ghost btn-icon" title="Sign out" onClick={doLogout}>
              <LogOut size={17} />
            </button>
          </div>
        </header>
        <main className="content"><Outlet /></main>
      </div>

      <AccountModal open={accountOpen} onClose={() => setAccountOpen(false)} />
    </div>
  )
}
