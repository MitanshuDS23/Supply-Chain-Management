import { Routes, Route, Navigate, useLocation } from 'react-router-dom'
import { useAuth } from './context/AuthContext.jsx'
import { ACCESS } from './auth/roles.js'
import Layout from './components/Layout.jsx'
import { Loading, NoAccess } from './components/ui.jsx'
import Login from './pages/Login.jsx'
import Signup from './pages/Signup.jsx'
import Dashboard from './pages/Dashboard.jsx'
import Products from './pages/Products.jsx'
import Suppliers from './pages/Suppliers.jsx'
import Inventory from './pages/Inventory.jsx'
import Orders from './pages/Orders.jsx'
import Recommendations from './pages/Recommendations.jsx'
import PurchaseOrders from './pages/PurchaseOrders.jsx'
import Warehouses from './pages/Warehouses.jsx'
import Shipments from './pages/Shipments.jsx'
import Invoices from './pages/Invoices.jsx'
import Notifications from './pages/Notifications.jsx'
import Users from './pages/Users.jsx'

/** Requires a session; otherwise redirects to /login and remembers where the user was going. */
function Protected({ children }) {
  const { user, ready } = useAuth()
  const location = useLocation()
  if (!ready) {
    return (
      <div className="center" style={{ minHeight: '100vh' }}>
        <Loading />
      </div>
    )
  }
  if (!user) {
    const cameFrom = location.pathname + location.search
    return <Navigate to="/login" replace state={{ from: cameFrom }} />
  }
  return children
}

/** Public auth pages bounce signed-in users back to where they came from. */
function PublicOnly({ children }) {
  const { user } = useAuth()
  const location = useLocation()
  if (user) {
    return <Navigate to={location.state?.from || '/'} replace />
  }
  return children
}

/** Role gate for a page (the backend enforces the same rules). */
function Allow({ rule, children }) {
  const { can } = useAuth()
  if (!can(rule)) {
    return <NoAccess />
  }
  return children
}

// Every page behind the role gate: its path, the roles that may open it and its component.
const PAGES = [
  { path: '/products', rule: ACCESS.products, Page: Products },
  { path: '/suppliers', rule: ACCESS.suppliers, Page: Suppliers },
  { path: '/inventory', rule: ACCESS.inventory, Page: Inventory },
  { path: '/orders', rule: ACCESS.orders, Page: Orders },
  { path: '/recommendations', rule: ACCESS.recommendations, Page: Recommendations },
  { path: '/purchase-orders', rule: ACCESS.purchaseOrders, Page: PurchaseOrders },
  { path: '/warehouses', rule: ACCESS.warehouses, Page: Warehouses },
  { path: '/shipments', rule: ACCESS.shipments, Page: Shipments },
  { path: '/invoices', rule: ACCESS.invoices, Page: Invoices },
  { path: '/notifications', rule: ACCESS.notifications, Page: Notifications },
  { path: '/users', rule: ACCESS.users, Page: Users },
]

export default function App() {
  return (
    <Routes>
      <Route path="/login" element={<PublicOnly><Login /></PublicOnly>} />
      <Route path="/signup" element={<PublicOnly><Signup /></PublicOnly>} />
      <Route element={<Protected><Layout /></Protected>}>
        <Route path="/" element={<Dashboard />} />
        {PAGES.map(({ path, rule, Page }) => (
          <Route key={path} path={path} element={<Allow rule={rule}><Page /></Allow>} />
        ))}
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  )
}
