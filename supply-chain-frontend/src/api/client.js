import axios from 'axios'

// Every call goes through the API gateway (ARCHITECTURE.md §1).
// Configured through .env (see .env.example):
//   VITE_API_BASE_URL   default '' = same origin; the Vite dev proxy forwards /api/** to GATEWAY_URL
//   VITE_API_TIMEOUT_MS request timeout in milliseconds (default 20000)
const BASE_URL = String(import.meta.env.VITE_API_BASE_URL || '').replace(/\/+$/, '')
const TIMEOUT_MS = Number(import.meta.env.VITE_API_TIMEOUT_MS) || 20000

export const http = axios.create({ baseURL: BASE_URL, timeout: TIMEOUT_MS })

/* ------------------------- Auth token plumbing ------------------------- */
let authToken = null
let unauthorizedHandler = null

/** Called by AuthContext whenever the session token changes. */
export function setAuthToken(token) {
  authToken = token || null
}

/** Called by AuthContext; invoked when the backend answers 401 to an authenticated call. */
export function setUnauthorizedHandler(fn) {
  unauthorizedHandler = fn
}

// Login and signup are the only calls that are sent without a token.
const PUBLIC_AUTH_URLS = ['/api/auth/login', '/api/auth/signup']

function isPublicAuthCall(config) {
  const url = String(config?.url || '')
  return PUBLIC_AUTH_URLS.some((publicUrl) => url.startsWith(publicUrl))
}

// Runs before every request: adds the token and remembers which token the request was sent with.
function attachToken(config) {
  if (authToken && !isPublicAuthCall(config)) {
    config.headers.Authorization = `Bearer ${authToken}`
    config.sentToken = authToken
  }
  return config
}

// True when a failed request means that the current session has ended.
function isSessionEnded(error) {
  const config = error?.config
  if (error?.response?.status !== 401) return false
  if (isPublicAuthCall(config)) return false
  if (config?.skipAuthRedirect) return false
  // Only a 401 for the *current* token ends the session: a late answer to a request sent
  // with a previous token (e.g. in flight across logout/login) must not log the new user out.
  if (!config?.sentToken) return false
  return config.sentToken === authToken
}

// Runs after every failed request: ends the session on a 401, then passes the error on to the caller.
function handleResponseError(error) {
  if (isSessionEnded(error)) {
    if (unauthorizedHandler) {
      unauthorizedHandler(error)
    } else {
      // No handler registered: clear the stored session and go to the sign-in page.
      try {
        localStorage.removeItem('scm_token')
        localStorage.removeItem('scm_user')
      } catch {
        // storage unavailable
      }
      if (window.location.pathname !== '/login') {
        window.location.assign('/login')
      }
    }
  }
  return Promise.reject(error)
}

http.interceptors.request.use(attachToken)
http.interceptors.response.use((response) => response, handleResponseError)

/* ----------------------------- Helpers ------------------------------ */

// Success bodies are usually { message, ... }; plain strings are tolerated too.
export function msgOf(data, fallback = '') {
  if (data == null) return fallback
  if (typeof data === 'string') {
    // An HTML page (for example a proxy error page) is not a message for the user.
    if (data.trim().startsWith('<')) return fallback
    return data
  }
  if (typeof data === 'object' && typeof data.message === 'string' && data.message) {
    return data.message
  }
  return fallback
}

/** HTTP status of a failed request, or 0 when there was no response at all. */
export function statusOf(error) {
  return error?.response?.status ?? 0
}

export function isForbidden(error) {
  return statusOf(error) === 403
}

export function isNotFound(error) {
  return statusOf(error) === 404
}

/** Bean-validation errors: { field: message } or null. */
export function fieldErrorsOf(error) {
  const fieldErrors = error?.response?.data?.fieldErrors
  if (fieldErrors && typeof fieldErrors === 'object' && Object.keys(fieldErrors).length) {
    return fieldErrors
  }
  return null
}

const STATUS_TEXT = {
  400: 'The request was invalid',
  401: 'Authentication required',
  403: 'You do not have permission to perform this action',
  404: 'Not found',
  409: 'The request conflicts with the current state',
  429: 'Too many attempts — please wait a moment and try again',
  500: 'Unexpected server error',
  502: 'Bad gateway — a backend service may be down',
  503: 'Service unavailable — please try again shortly',
  504: 'Gateway timeout',
}

const GATEWAY_DOWN = 'Cannot reach the API gateway — is it running? (check GATEWAY_URL / VITE_API_BASE_URL)'

/** Turn any axios error into a readable message: {status, message, fieldErrors?} → text. */
export function errMsg(error) {
  if (!error) return 'Something went wrong'

  const response = error.response
  if (!response) {
    // No answer at all: a timeout or a network problem.
    if (error.code === 'ECONNABORTED') return 'Request timed out'
    if (error.code === 'ERR_NETWORK') return GATEWAY_DOWN
    return error.message || 'Something went wrong'
  }

  const requestId = response.headers?.['x-request-id']
  let message = msgOf(response.data)

  // The dev proxy answers a bare, empty 500 when the gateway itself is unreachable
  // (the real gateway always sets X-Request-Id).
  if (!message && response.status >= 500 && !requestId && !response.data) return GATEWAY_DOWN

  if (!message) {
    message = STATUS_TEXT[response.status] || `Request failed (${response.status})`
  }

  // Add one line for every invalid field.
  const fieldErrors = fieldErrorsOf(error)
  if (fieldErrors) {
    const lines = Object.entries(fieldErrors).map(([field, text]) => `• ${field}: ${text}`)
    message = [message, ...lines].join('\n')
  }

  // The gateway tags every response with X-Request-Id; quote it on server errors for tracing.
  if (response.status >= 500 && requestId) {
    message += ` (ref ${requestId})`
  }
  return message
}

// Spring Page ({content,totalElements,...}) or a bare array -> array.
export function asList(data) {
  if (Array.isArray(data)) return data
  if (Array.isArray(data?.content)) return data.content
  return []
}

// Spring Page or a bare array -> { items, totalElements, totalPages, number, size }
export function asPage(data) {
  // A bare array counts as one page that holds everything.
  if (Array.isArray(data)) {
    return {
      items: data,
      totalElements: data.length,
      totalPages: data.length ? 1 : 0,
      number: 0,
      size: data.length,
    }
  }
  return {
    items: Array.isArray(data?.content) ? data.content : [],
    totalElements: data?.totalElements ?? 0,
    totalPages: data?.totalPages ?? 0,
    number: data?.number ?? 0,
    size: data?.size ?? 0,
  }
}

// Builds the axios config for a query string.
// Empty values are dropped so the backend sees "not set" instead of "".
function query(params) {
  const filled = {}
  for (const [name, value] of Object.entries(params || {})) {
    if (value !== '' && value !== null && value !== undefined) {
      filled[name] = value
    }
  }
  return { params: filled }
}

// Each of these sends one request and returns the response body.
async function httpGet(url, config) {
  const response = await http.get(url, config)
  return response.data
}

async function httpPost(url, body, config) {
  const response = await http.post(url, body, config)
  return response.data
}

async function httpPut(url, body, config) {
  const response = await http.put(url, body, config)
  return response.data
}

async function httpDelete(url, config) {
  const response = await http.delete(url, config)
  return response.data
}

/* ------------------------------- Auth ------------------------------- */
export const Auth = {
  // POST /api/auth/login {email | username, password} – the email field may hold a username.
  login(identifier, password) {
    const id = String(identifier || '').trim()
    let body
    if (id.includes('@')) {
      body = { email: id, password }
    } else {
      body = { email: id, username: id, password }
    }
    return httpPost('/api/auth/login', body)
  },
  signup(body) {
    return httpPost('/api/auth/signup', body)
  },
  me() {
    return httpGet('/api/auth/me')
  },
  // Sent with the token captured at sign-out (the session is already cleared locally).
  logout(token) {
    return httpPost('/api/auth/logout', null, {
      headers: { Authorization: `Bearer ${token}` },
      skipAuthRedirect: true,
      timeout: 5000,
    })
  },
}

/* ------------------------------ Users ------------------------------- */
export const Users = {
  async list({ role, search, page = 0, size = 20 } = {}) {
    const data = await httpGet('/api/users', query({ role, search, page, size }))
    return asPage(data)
  },
  get(id) {
    return httpGet(`/api/users/${encodeURIComponent(id)}`)
  },
  create(body) {
    return httpPost('/api/users', body)
  },
  update(id, body) {
    return httpPut(`/api/users/${encodeURIComponent(id)}`, body)
  },
  setRole(id, role) {
    return httpPut(`/api/users/${encodeURIComponent(id)}/role`, { role })
  },
  setStatus(id, active) {
    return httpPut(`/api/users/${encodeURIComponent(id)}/status`, { active })
  },
  // Self must send the old password; an ADMIN reset sends none.
  changePassword(id, oldpassword, newpassword) {
    const body = { oldpassword: oldpassword || null, newpassword }
    return httpPut(`/api/users/${encodeURIComponent(id)}/password`, body)
  },
  remove(id) {
    return httpDelete(`/api/users/${encodeURIComponent(id)}`)
  },
}

/* ----------------------------- Products ----------------------------- */
export const Products = {
  async list(pageNo = 0, pageSize = 500) {
    const data = await httpGet('/api/products', query({ pageNo, pageSize }))
    return asPage(data)
  },
  get(id) {
    return httpGet(`/api/products/${id}`)
  },
  // -> {message, product}
  create(body) {
    return httpPost('/api/products', body)
  },
  // -> {message, product}
  update(id, body) {
    return httpPut(`/api/products/${id}`, body)
  },
  // -> {message}
  remove(id) {
    return httpDelete(`/api/products/${id}`)
  },
  async search(keyword) {
    const data = await httpGet('/api/products/search', query({ keyword }))
    return asList(data)
  },
  async byCategory(c) {
    const data = await httpGet(`/api/products/category/${encodeURIComponent(c)}`)
    return asList(data)
  },
  async bySupplier(id) {
    const data = await httpGet(`/api/products/supplier/${encodeURIComponent(id)}`)
    return asList(data)
  },
}

/* ----------------------------- Suppliers ---------------------------- */
export const Suppliers = {
  async list(pageNo = 0, pageSize = 500) {
    const data = await httpGet('/api/suppliers', query({ pageNo, pageSize }))
    return asList(data)
  },
  get(id) {
    return httpGet(`/api/suppliers/${encodeURIComponent(id)}`)
  },
  // -> {message, supplier}
  create(body) {
    return httpPost('/api/suppliers', body)
  },
  update(id, body) {
    return httpPut(`/api/suppliers/${encodeURIComponent(id)}`, body)
  },
  remove(id) {
    return httpDelete(`/api/suppliers/${encodeURIComponent(id)}`)
  },
  updateRating(id, rating) {
    return httpPut(`/api/suppliers/${encodeURIComponent(id)}/rating`, { rating })
  },
  async topRated(minRating = 4) {
    const data = await httpGet('/api/suppliers/top-rated', query({ minRating }))
    return asList(data)
  },
}

/* ----------------------------- Inventory ---------------------------- */
// Stock-changing calls answer {message, inventory}.
export const Inventory = {
  async list(pageNo = 0, pageSize = 500) {
    const data = await httpGet('/api/inventory', query({ pageNo, pageSize }))
    return asList(data)
  },
  get(productId) {
    return httpGet(`/api/inventory/${productId}`)
  },
  async lowStock() {
    const data = await httpGet('/api/inventory/low-stock')
    return asList(data)
  },
  create(body) {
    return httpPost('/api/inventory', body)
  },
  restock(productId, body) {
    return httpPut(`/api/inventory/restock/${productId}`, body)
  },
  reduce(productId, body) {
    return httpPut(`/api/inventory/reduce/${productId}`, body)
  },
  release(productId, body) {
    return httpPut(`/api/inventory/release/${productId}`, body)
  },
  adjust(productId, body) {
    return httpPut(`/api/inventory/adjust/${productId}`, body)
  },
  async transactions(productId, page = 0, size = 15) {
    const data = await httpGet(`/api/inventory/${productId}/transactions`, query({ page, size }))
    return asPage(data)
  },
  salesRate(productId, days = 30) {
    return httpGet(`/api/inventory/${productId}/sales-rate`, query({ days }))
  },
  setReorder(productId, reorderLevel) {
    return httpPut(`/api/inventory/reorder-level/${productId}`, { reorderLevel })
  },
  setConsumption(productId, averageDailyConsumption) {
    return httpPut(`/api/inventory/consumption/${productId}`, { averageDailyConsumption })
  },
}

/* ------------------------------ Orders ------------------------------ */
export const Orders = {
  async list(pageNo = 0, pageSize = 20) {
    const data = await httpGet('/api/orders', query({ pageNo, pageSize }))
    return asPage(data)
  },
  async my() {
    const data = await httpGet('/api/orders/my')
    return asList(data)
  },
  get(id) {
    return httpGet(`/api/orders/${id}`)
  },
  async byStatus(status) {
    const data = await httpGet(`/api/orders/status/${encodeURIComponent(status)}`)
    return asList(data)
  },
  place(body) {
    return httpPost('/api/orders', body)
  },
  accept(id) {
    return httpPut(`/api/orders/${id}/accept`)
  },
  transfer(id, deliveryAgentId) {
    return httpPut(`/api/orders/${id}/transfer/${encodeURIComponent(deliveryAgentId)}`)
  },
  deliver(id) {
    return httpPut(`/api/orders/${id}/deliver`)
  },
  cancel(id) {
    return httpPut(`/api/orders/${id}/cancel`)
  },
  remove(id) {
    return httpDelete(`/api/orders/${id}`)
  },
}

/* -------------------------- Recommendations ------------------------- */
export const Recommendations = {
  async all() {
    const data = await httpGet('/api/recommendations')
    return asList(data)
  },
  forProduct(productId) {
    return httpGet(`/api/recommendations/${productId}`)
  },
  async alerts() {
    const data = await httpGet('/api/recommendations/alerts')
    return asList(data)
  },
  async threshold(percent) {
    const data = await httpGet(`/api/recommendations/threshold/${percent}`)
    return asList(data)
  },
  // -> {total, critical, high, medium}
  summary() {
    return httpGet('/api/recommendations/summary')
  },
  async topProducts(limit = 10) {
    const data = await httpGet('/api/recommendations/top-products', query({ limit }))
    return asList(data)
  },
  async events() {
    const data = await httpGet('/api/recommendations/events')
    return asList(data)
  },
}

/* -------------------------- Purchase orders ------------------------- */
export const PurchaseOrders = {
  async list({ status, supplierId, page = 0, size = 20 } = {}) {
    const data = await httpGet('/api/purchase-orders', query({ status, supplierId, page, size }))
    return asPage(data)
  },
  get(id) {
    return httpGet(`/api/purchase-orders/${id}`)
  },
  create(body) {
    return httpPost('/api/purchase-orders', body)
  },
  update(id, body) {
    return httpPut(`/api/purchase-orders/${id}`, body)
  },
  submit(id) {
    return httpPut(`/api/purchase-orders/${id}/submit`)
  },
  approve(id) {
    return httpPut(`/api/purchase-orders/${id}/approve`)
  },
  send(id) {
    return httpPut(`/api/purchase-orders/${id}/send`)
  },
  cancel(id) {
    return httpPut(`/api/purchase-orders/${id}/cancel`)
  },
  receive(id, items) {
    return httpPut(`/api/purchase-orders/${id}/receive`, { items })
  },
  summary() {
    return httpGet('/api/purchase-orders/summary')
  },
}

/* ---------------------------- Warehouses ---------------------------- */
export const Warehouses = {
  async list(activeOnly) {
    const data = await httpGet('/api/warehouses', query({ activeOnly }))
    return asList(data)
  },
  get(id) {
    return httpGet(`/api/warehouses/${id}`)
  },
  create(body) {
    return httpPost('/api/warehouses', body)
  },
  update(id, body) {
    return httpPut(`/api/warehouses/${id}`, body)
  },
  remove(id) {
    return httpDelete(`/api/warehouses/${id}`)
  },
  async stock(id) {
    const data = await httpGet(`/api/warehouses/${id}/stock`)
    return asList(data)
  },
  utilization(id) {
    return httpGet(`/api/warehouses/${id}/utilization`)
  },
  receive(id, body) {
    return httpPost(`/api/warehouses/${id}/stock/receive`, body)
  },
  pick(id, body) {
    return httpPost(`/api/warehouses/${id}/stock/pick`, body)
  },
  adjust(id, body) {
    return httpPut(`/api/warehouses/${id}/stock/adjust`, body)
  },
}

export const Transfers = {
  async list(status) {
    const data = await httpGet('/api/transfers', query({ status }))
    return asList(data)
  },
  get(id) {
    return httpGet(`/api/transfers/${id}`)
  },
  create(body) {
    return httpPost('/api/transfers', body)
  },
  dispatch(id) {
    return httpPut(`/api/transfers/${id}/dispatch`)
  },
  complete(id) {
    return httpPut(`/api/transfers/${id}/complete`)
  },
  cancel(id) {
    return httpPut(`/api/transfers/${id}/cancel`)
  },
}

/* ----------------------------- Shipments ---------------------------- */
export const Shipments = {
  async list({ status, page = 0, size = 20 } = {}) {
    const data = await httpGet('/api/shipments', query({ status, page, size }))
    return asPage(data)
  },
  /** The calling customer's own shipments. */
  async mine({ status, page = 0, size = 20 } = {}) {
    const data = await httpGet('/api/shipments/my', query({ status, page, size }))
    return asPage(data)
  },
  get(id) {
    return httpGet(`/api/shipments/${id}`)
  },
  // May answer a single shipment or a list – always return a list.
  async byOrder(orderId) {
    const data = await httpGet(`/api/shipments/order/${orderId}`)
    if (Array.isArray(data) || Array.isArray(data?.content)) {
      return asList(data)
    }
    if (data) {
      return [data]
    }
    return []
  },
  track(trackingNumber) {
    return httpGet(`/api/shipments/track/${encodeURIComponent(trackingNumber)}`)
  },
  create(body) {
    return httpPost('/api/shipments', body)
  },
  assign(id, body) {
    return httpPut(`/api/shipments/${id}/assign`, body)
  },
  updateStatus(id, body) {
    return httpPut(`/api/shipments/${id}/status`, body)
  },
  cancel(id) {
    return httpPut(`/api/shipments/${id}/cancel`)
  },
}

/* ----------------------------- Invoices ----------------------------- */
export const Invoices = {
  async list({ status, type, partyId, page = 0, size = 20 } = {}) {
    const data = await httpGet('/api/invoices', query({ status, type, partyId, page, size }))
    return asPage(data)
  },
  get(id) {
    return httpGet(`/api/invoices/${id}`)
  },
  byOrder(orderId) {
    return httpGet(`/api/invoices/order/${orderId}`)
  },
  create(body) {
    return httpPost('/api/invoices', body)
  },
  pay(id, body) {
    return httpPost(`/api/invoices/${id}/payments`, body)
  },
  async payments(id) {
    const data = await httpGet(`/api/invoices/${id}/payments`)
    return asList(data)
  },
  cancel(id) {
    return httpPut(`/api/invoices/${id}/cancel`)
  },
  summary() {
    return httpGet('/api/invoices/summary')
  },
  overdueCheck() {
    return httpPost('/api/invoices/overdue-check')
  },
}

/* --------------------------- Notifications -------------------------- */
export const NOTIFICATIONS_CHANGED = 'scm:notifications-changed'

// Tells the bell in the top bar that the unread count may have changed.
export function notifyNotificationsChanged() {
  return window.dispatchEvent(new Event(NOTIFICATIONS_CHANGED))
}

export const Notifications = {
  async mine({ unreadOnly, page = 0, size = 20 } = {}) {
    // unreadOnly is only sent when it is switched on.
    const params = { unreadOnly: unreadOnly || undefined, page, size }
    const data = await httpGet('/api/notifications/me', query(params))
    return asPage(data)
  },
  async unreadCount() {
    const data = await httpGet('/api/notifications/me/unread-count')
    // The answer is either a bare number or { count }.
    let count
    if (typeof data === 'number') {
      count = data
    } else {
      count = data?.count
    }
    return Number(count) || 0
  },
  markRead(id) {
    return httpPut(`/api/notifications/${id}/read`)
  },
  markAllRead() {
    return httpPut('/api/notifications/me/read-all')
  },
  async all({ type, severity, page = 0, size = 20 } = {}) {
    const data = await httpGet('/api/notifications', query({ type, severity, page, size }))
    return asPage(data)
  },
  create(body) {
    return httpPost('/api/notifications', body)
  },
  remove(id) {
    return httpDelete(`/api/notifications/${id}`)
  },
}
