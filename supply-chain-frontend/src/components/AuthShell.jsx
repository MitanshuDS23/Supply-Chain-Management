import { Link } from 'react-router-dom'
import { Boxes, ShieldCheck, Zap, BarChart3 } from 'lucide-react'

// Logo box in the panel with the headline.
const heroLogoStyle = {
  width: 40,
  height: 40,
  borderRadius: 11,
  background: 'rgba(255,255,255,.15)',
  display: 'grid',
  placeItems: 'center',
}

// Smaller logo box above the form.
const cardLogoStyle = {
  width: 30,
  height: 30,
  borderRadius: 8,
  background: 'linear-gradient(135deg,#6366f1,#8b5cf6)',
  display: 'grid',
  placeItems: 'center',
  color: '#fff',
}

/**
 * Shared two-column frame for the sign-in and sign-up pages.
 * `active` is the tab to highlight: 'signin' or 'signup'.
 */
export default function AuthShell({ active, children }) {
  return (
    <div className="login-wrap">
      <div className="login-hero">
        <div className="glow" />
        {/* position: relative keeps the next three blocks in front of the absolutely positioned glow. */}
        <div className="row" style={{ gap: 12, position: 'relative' }}>
          <div className="logo" style={heroLogoStyle}><Boxes size={22} /></div>
          <strong style={{ fontSize: 18 }}>SupplyChain</strong>
        </div>
        <div style={{ position: 'relative' }}>
          <h1>Run your supermarket supply chain from one console.</h1>
          <p>
            Catalog, inventory, orders, procurement, warehouses, shipments and billing — unified behind
            one secure API gateway.
          </p>
        </div>
        <div className="login-feat" style={{ position: 'relative' }}>
          <div>
            <span className="fi"><Zap size={16} /></span> Real-time stock, order and shipment events
          </div>
          <div>
            <span className="fi"><BarChart3 size={16} /></span> Dashboards, restock recommendations and invoices
          </div>
          <div>
            <span className="fi"><ShieldCheck size={16} /></span> JWT sign-in with role-based access
          </div>
        </div>
      </div>

      <div className="login-form-side">
        <div className="login-card">
          <div className="lc-brand">
            <div className="logo" style={cardLogoStyle}><Boxes size={17} /></div> SupplyChain
          </div>
          <div className="tabs">
            <Link to="/login" replace className={active === 'signin' ? 'active' : ''}>Sign in</Link>
            <Link to="/signup" replace className={active === 'signup' ? 'active' : ''}>Sign up</Link>
          </div>
          {children}
        </div>
      </div>
    </div>
  )
}
