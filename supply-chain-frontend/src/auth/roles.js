// Mirrors com.example.common.security.Authz (docs/ARCHITECTURE.md §3).
// The backend is the real gate; these rules only decide what the UI shows.

export const ROLES = [
  'ADMIN', 'MANAGER', 'PROCUREMENT_OFFICER', 'WAREHOUSE_STAFF',
  'DELIVERY_AGENT', 'FINANCE', 'SUPPLIER', 'CUSTOMER',
]

export const ROLE_LABEL = {
  ADMIN: 'Admin',
  MANAGER: 'Manager',
  PROCUREMENT_OFFICER: 'Procurement officer',
  WAREHOUSE_STAFF: 'Warehouse staff',
  DELIVERY_AGENT: 'Delivery agent',
  FINANCE: 'Finance',
  SUPPLIER: 'Supplier',
  CUSTOMER: 'Customer',
  SERVICE: 'Service',
}

/** Display name of a role. An unknown role is shown as it is, no role as a dash. */
export function roleLabel(role) {
  if (ROLE_LABEL[role]) return ROLE_LABEL[role]
  if (role) return String(role)
  return '—'
}

// ADMIN and SERVICE are always included (same as Authz.BASE).
function base(...roles) {
  return ['ADMIN', 'SERVICE', ...roles]
}

export const AUTHZ = {
  AUTHENTICATED: '*',
  ADMIN: base(),
  MANAGEMENT: base('MANAGER'),
  STAFF: base('MANAGER', 'PROCUREMENT_OFFICER', 'WAREHOUSE_STAFF', 'DELIVERY_AGENT', 'FINANCE'),
  CATALOG_WRITE: base('MANAGER', 'PROCUREMENT_OFFICER'),
  INVENTORY_WRITE: base('MANAGER', 'WAREHOUSE_STAFF'),
  PROCUREMENT: base('MANAGER', 'PROCUREMENT_OFFICER'),
  PROCUREMENT_READ: base('MANAGER', 'PROCUREMENT_OFFICER', 'WAREHOUSE_STAFF', 'FINANCE', 'SUPPLIER'),
  WAREHOUSE: base('MANAGER', 'WAREHOUSE_STAFF'),
  LOGISTICS: base('MANAGER', 'WAREHOUSE_STAFF', 'DELIVERY_AGENT'),
  DELIVERY: base('MANAGER', 'DELIVERY_AGENT', 'WAREHOUSE_STAFF'),
  FINANCE: base('MANAGER', 'FINANCE'),
  ORDER_CREATE: base('MANAGER', 'CUSTOMER'),
  ORDER_MANAGE: base('MANAGER', 'WAREHOUSE_STAFF'),
}

/** Union of several rules (or plain role names). */
export function anyOf(...rules) {
  // '*' means "any signed-in user", so the union is '*' as well.
  if (rules.includes('*')) return '*'
  // Join the role lists and drop duplicates.
  const allRoles = rules.flat()
  return [...new Set(allRoles)]
}

/** True when the role list satisfies the rule ('*' = any authenticated user). */
export function allows(roles, rule) {
  if (!roles || roles.length === 0) return false
  if (rule === '*' || rule == null) return true
  // A rule is a list of roles, or a single role name.
  const allowedRoles = Array.isArray(rule) ? rule : [rule]
  return roles.some((role) => allowedRoles.includes(role))
}

// Which roles may open each page (matches the read rules of each endpoint family).
export const ACCESS = {
  dashboard: AUTHZ.AUTHENTICATED,
  products: AUTHZ.AUTHENTICATED,
  suppliers: AUTHZ.STAFF,
  inventory: AUTHZ.STAFF,
  orders: anyOf(AUTHZ.STAFF, ['CUSTOMER']),
  recommendations: AUTHZ.STAFF,
  purchaseOrders: AUTHZ.PROCUREMENT_READ,
  warehouses: AUTHZ.AUTHENTICATED,
  shipments: anyOf(AUTHZ.LOGISTICS, ['CUSTOMER']),
  invoices: anyOf(AUTHZ.FINANCE, ['CUSTOMER', 'SUPPLIER']),
  notifications: AUTHZ.AUTHENTICATED,
  users: AUTHZ.MANAGEMENT,
}
