// Mirrors com.example.common.security.Authz (docs/ARCHITECTURE.md §3).
// The backend is the real gate; these rules only decide what the UI shows.

// Roles a user can have (they fill the role dropdowns). SERVICE is left out: only backend services use it.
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

/** ADMIN and SERVICE are always included (as in the backend's Authz). */
function base(...roles) {
  return ['ADMIN', 'SERVICE', ...roles]
}

// Named rules ("authz" = authorization). A rule is a list of allowed roles; '*' means every signed-in user.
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

/** True when one of the user's roles is allowed by the rule. */
export function allows(roles, rule) {
  // No roles (for example not signed in): nothing is allowed, not even '*'.
  if (!roles || roles.length === 0) return false
  // A missing rule (null or undefined, hence `==`) counts as '*'.
  if (rule === '*' || rule == null) return true
  // A rule is a list of roles, or a single role name.
  const allowedRoles = Array.isArray(rule) ? rule : [rule]
  return roles.some((role) => allowedRoles.includes(role))
}

// Which roles may open each page. Suppliers and inventory are stricter here than in the backend,
// which lets every signed-in user read those lists.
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
