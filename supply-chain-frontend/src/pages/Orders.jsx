import { useEffect, useMemo, useRef, useState } from 'react'
import {
  Plus, ShoppingCart, Eye, Trash2, Check, Truck, PackageCheck, X, Ban, RefreshCw, MapPin,
} from 'lucide-react'
import {
  Orders as OrdersApi, Products as ProductsApi, Shipments as ShipmentsApi, Users as UsersApi,
  errMsg, msgOf, isNotFound,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import { useClampPage, useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea, Select, Pager, KV, SectionLabel,
  Timeline, Loading, EmptyState, LoadError, StatusBadge, money, num, dtTime, humanize,
} from '../components/ui.jsx'

const STATUSES = ['PLACED', 'CONFIRMED', 'SHIPPED', 'DELIVERED', 'CANCELLED']
const TABS = ['ALL', ...STATUSES]
const PAGE_SIZE = 20
const LINE_ITEM_COLUMNS = [
  { label: 'Product' },
  { label: 'Qty', num: true },
  { label: 'Unit', num: true },
  { label: 'Total', num: true },
]

// A fresh "New order" form with one empty line.
function newOrderForm() {
  return { customerid: '', shippingAddress: '', notes: '', lines: [{ productId: '', quantity: 1 }] }
}

// Sort helper: newest order (highest id) first.
function byNewest(a, b) {
  return (b.id ?? 0) - (a.id ?? 0)
}

// Total of one order line; worked out from price and quantity when the backend did not send it.
function lineTotalOf(item) {
  return item.totalPrice ?? (item.unitPrice || 0) * (item.quantity || 0)
}

// What is wrong with the "New order" form, as { title }; null when it is valid.
function findOrderProblem(form) {
  let itemCount = 0
  for (const line of form.lines) {
    // Lines without a product are ignored.
    if (!line.productId) continue
    const quantity = Number(line.quantity)
    if (!Number.isInteger(quantity) || quantity <= 0) {
      return { title: 'Quantities must be whole numbers greater than 0' }
    }
    itemCount++
  }
  if (itemCount === 0) return { title: 'Add at least one item' }
  if (!form.shippingAddress.trim()) return { title: 'Shipping address is required' }
  return null
}

// POST body for a new order. A product chosen on several lines is sent once, with the quantities added up.
function buildOrderBody(form, mayOrderForOthers) {
  const quantityByProduct = new Map()
  for (const line of form.lines) {
    if (!line.productId) continue
    const alreadyOrdered = quantityByProduct.get(line.productId) || 0
    quantityByProduct.set(line.productId, alreadyOrdered + Number(line.quantity))
  }
  const items = []
  for (const [productId, quantity] of quantityByProduct) {
    items.push({ productId: Number(productId), quantity })
  }
  const body = {
    items,
    shippingAddress: form.shippingAddress.trim(),
    notes: form.notes.trim() || null,
  }
  // Managers may order for another customer; without it the order belongs to the caller.
  if (mayOrderForOthers && form.customerid.trim()) body.customerid = form.customerid.trim()
  return body
}

export default function Orders() {
  const toast = useToast()
  const { can, hasRole, username } = useAuth()
  const isStaff = can(AUTHZ.STAFF)
  const isCustomer = hasRole('CUSTOMER') && !isStaff
  const canCreate = can(AUTHZ.ORDER_CREATE)
  const canManage = can(AUTHZ.ORDER_MANAGE)
  const canDeliver = can(AUTHZ.DELIVERY)
  const isAdmin = can(AUTHZ.ADMIN)
  const placesForOthers = can(AUTHZ.MANAGEMENT)

  const [statusTab, setStatusTab] = useState('ALL')
  const [page, setPage] = useState(0)
  // Order shown in the detail dialog (null when closed).
  const [viewedOrder, setViewedOrder] = useState(null)
  // Id of that order; answers that arrive late for another order are dropped.
  const viewedOrderId = useRef(null)
  // Shipments of the viewed order: null while loading, 'hidden' when they may not be shown, else a list.
  const [shipments, setShipments] = useState(null)
  // Cancel / delete waiting for confirmation: { kind: 'cancel' | 'delete', order }.
  const [confirmAction, setConfirmAction] = useState(null)
  // Id of the order an action is running for (0 = none).
  const [busyOrderId, setBusyOrderId] = useState(0)
  const [deliveryAgentId, setDeliveryAgentId] = useState('')
  const [deliveryAgents, setDeliveryAgents] = useState([])
  const [products, setProducts] = useState([])
  const [createOpen, setCreateOpen] = useState(false)
  const [form, setForm] = useState(newOrderForm)
  const [placing, setPlacing] = useState(false)

  // Customers: GET /orders/my (filtered by tab in the browser).
  // Staff: paged GET /orders for "All", or GET /orders/status/{status} for the other tabs.
  const loadOrders = async () => {
    if (isCustomer) {
      const myOrders = await OrdersApi.my()
      return { mode: 'all', items: myOrders.sort(byNewest) }
    }
    if (statusTab === 'ALL') {
      const orderPage = await OrdersApi.list(page, PAGE_SIZE)
      return { mode: 'page', ...orderPage }
    }
    const orders = await OrdersApi.byStatus(statusTab)
    return { mode: 'all', items: orders.sort(byNewest) }
  }
  const { data, loading, error, reload } = useLoader(
    loadOrders,
    [statusTab, page, isCustomer],
    { onError: (loadError) => toast.error('Failed to load orders', errMsg(loadError)) },
  )

  useClampPage(data?.mode === 'page' ? data : null, page, setPage)

  // Orders shown in the table.
  const visibleOrders = useMemo(() => {
    const orders = data?.items || []
    if (isCustomer && statusTab !== 'ALL') return orders.filter((order) => order.status === statusTab)
    return orders
  }, [data, isCustomer, statusTab])

  // Number of orders per tab (customers only, because they have all their orders loaded).
  const tabCounts = useMemo(() => {
    if (!isCustomer || !data) return null
    const counts = { ALL: data.items.length }
    for (const status of STATUSES) {
      counts[status] = data.items.filter((order) => order.status === status).length
    }
    return counts
  }, [data, isCustomer])

  // Delivery agents suggested when handing an order over.
  useEffect(() => {
    if (!placesForOthers) return
    UsersApi.list({ role: 'DELIVERY_AGENT', size: 100 })
      .then((userPage) => setDeliveryAgents(userPage.items))
      .catch(() => setDeliveryAgents([]))
  }, [placesForOthers])

  // ---------- permissions per order ----------
  const isOwner = (order) => order.customerid === username

  // PLACED: staff who manage orders, or the customer who placed it. CONFIRMED: staff only.
  const canCancel = (order) => {
    if (order.status === 'PLACED') return canManage || isOwner(order)
    if (order.status === 'CONFIRMED') return canManage
    return false
  }

  // ---------- view ----------
  const closeView = () => {
    viewedOrderId.current = null
    setViewedOrder(null)
  }

  // A detail request may finish after the dialog was closed or another order was opened:
  // only use its answer for the order that is still on screen.
  const showFresh = (orderId, freshOrder) => {
    setViewedOrder((current) => (current?.id === orderId ? freshOrder : current))
  }

  const openView = async (order) => {
    viewedOrderId.current = order.id
    setViewedOrder(order)
    setDeliveryAgentId('')
    setShipments(null)
    try {
      showFresh(order.id, await OrdersApi.get(order.id))
    } catch {
      // keep the copy from the list
    }
    try {
      const orderShipments = await ShipmentsApi.byOrder(order.id)
      if (viewedOrderId.current === order.id) setShipments(orderShipments)
    } catch (shipmentError) {
      // "Not found" means no shipment yet; any other error hides the tracking section.
      if (viewedOrderId.current === order.id) setShipments(isNotFound(shipmentError) ? [] : 'hidden')
    }
  }

  // Runs one action on an order (accept, ship, deliver, cancel, delete). Returns true when it worked.
  const runAction = async (apiCall, order, successTitle) => {
    setBusyOrderId(order.id)
    try {
      const response = await apiCall()
      toast.success(successTitle, msgOf(response, `Order #${order.id}`))
      reload()
      if (viewedOrderId.current === order.id) {
        // The answer is { message, order } or the order itself; if it is neither, fetch the order again.
        let freshOrder = response?.order
        if (freshOrder == null && response?.id === order.id) freshOrder = response
        if (!freshOrder) {
          try {
            freshOrder = await OrdersApi.get(order.id)
          } catch {
            freshOrder = null
          }
        }
        if (freshOrder) {
          showFresh(order.id, freshOrder)
        } else if (viewedOrderId.current === order.id) {
          closeView()
        }
      }
      return true
    } catch (actionError) {
      toast.error('Action failed', errMsg(actionError))
      return false
    } finally {
      setBusyOrderId(0)
    }
  }

  const acceptOrder = (order) => runAction(() => OrdersApi.accept(order.id), order, 'Order confirmed')
  const deliverOrder = (order) => runAction(() => OrdersApi.deliver(order.id), order, 'Order delivered')

  // Hands the viewed order over to the typed delivery agent (the order becomes SHIPPED).
  const shipOrder = async () => {
    const agent = deliveryAgentId.trim()
    if (!agent) {
      toast.error('Enter the delivery agent username')
      return
    }
    const shipped = await runAction(
      () => OrdersApi.transfer(viewedOrder.id, agent),
      viewedOrder,
      'Order shipped',
    )
    if (shipped) setDeliveryAgentId('')
  }

  // Runs the cancel or delete that was confirmed in the dialog.
  const runConfirmedAction = async () => {
    const { kind, order } = confirmAction
    let succeeded
    if (kind === 'cancel') {
      succeeded = await runAction(() => OrdersApi.cancel(order.id), order, 'Order cancelled')
    } else {
      succeeded = await runAction(() => OrdersApi.remove(order.id), order, 'Order deleted')
    }
    if (!succeeded) return
    setConfirmAction(null)
    if (kind === 'delete' && viewedOrderId.current === order.id) closeView()
  }

  // ---------- create ----------
  const openCreate = async () => {
    setForm(newOrderForm())
    setCreateOpen(true)
    if (products.length) return
    try {
      const productPage = await ProductsApi.list(0, 500)
      setProducts(productPage.items)
    } catch (productsError) {
      toast.error('Could not load products', errMsg(productsError))
    }
  }

  const priceOf = (productId) => {
    const product = products.find((item) => String(item.id) === String(productId))
    return product?.price || 0
  }
  const lineTotal = (line) => priceOf(line.productId) * (Number(line.quantity) || 0)
  const formTotal = form.lines.reduce((sum, line) => sum + lineTotal(line), 0)

  const updateForm = (changes) => setForm({ ...form, ...changes })

  const updateLine = (lineIndex, changes) => {
    setForm((current) => ({
      ...current,
      lines: current.lines.map((line, index) => (index === lineIndex ? { ...line, ...changes } : line)),
    }))
  }

  const addLine = () => {
    setForm((current) => ({ ...current, lines: [...current.lines, { productId: '', quantity: 1 }] }))
  }

  const removeLine = (lineIndex) => {
    setForm((current) => ({
      ...current,
      lines: current.lines.filter((_line, index) => index !== lineIndex),
    }))
  }

  const placeOrder = async (event) => {
    event?.preventDefault()
    const problem = findOrderProblem(form)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const body = buildOrderBody(form, placesForOthers)

    setPlacing(true)
    try {
      const response = await OrdersApi.place(body)
      const orderId = response?.order?.id ?? response?.id
      const fallbackMessage = orderId ? `Order #${orderId} · stock reserved` : ''
      toast.success('Order placed', msgOf(response, fallbackMessage))
      setCreateOpen(false)
      // The new order is PLACED: switch to a tab that shows it, or reload the current one.
      if (statusTab !== 'ALL' && statusTab !== 'PLACED') {
        setStatusTab('ALL')
      } else {
        reload()
      }
    } catch (placeError) {
      toast.error('Could not place order', errMsg(placeError))
    } finally {
      setPlacing(false)
    }
  }

  const selectTab = (status) => {
    setStatusTab(status)
    setPage(0)
  }

  // Icon buttons at the end of a table row.
  const renderRowActions = (order) => (
    <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
      {canManage && order.status === 'PLACED' && (
        <Button
          variant="ghost"
          size="sm"
          className="btn-icon"
          title="Accept (confirm)"
          onClick={() => acceptOrder(order)}
          disabled={busyOrderId === order.id}
        >
          <Check size={15} />
        </Button>
      )}
      {canManage && order.status === 'CONFIRMED' && (
        <Button
          variant="ghost"
          size="sm"
          className="btn-icon"
          title="Assign delivery agent & ship"
          onClick={() => openView(order)}
        >
          <Truck size={15} />
        </Button>
      )}
      {canDeliver && order.status === 'SHIPPED' && (
        <Button
          variant="ghost"
          size="sm"
          className="btn-icon"
          title="Mark delivered"
          onClick={() => deliverOrder(order)}
          disabled={busyOrderId === order.id}
        >
          <PackageCheck size={15} />
        </Button>
      )}
      {canCancel(order) && (
        <Button
          variant="ghost"
          size="sm"
          className="btn-icon"
          title="Cancel order"
          onClick={() => setConfirmAction({ kind: 'cancel', order })}
          style={{ color: 'var(--warning)' }}
        >
          <Ban size={15} />
        </Button>
      )}
      <Button variant="ghost" size="sm" className="btn-icon" title="View" onClick={() => openView(order)}>
        <Eye size={15} />
      </Button>
      {isAdmin && (
        <Button
          variant="ghost"
          size="sm"
          className="btn-icon"
          title="Delete"
          onClick={() => setConfirmAction({ kind: 'delete', order })}
          style={{ color: 'var(--danger)' }}
        >
          <Trash2 size={15} />
        </Button>
      )}
    </div>
  )

  const renderEmptyState = () => {
    let message
    if (statusTab !== 'ALL') {
      message = `No ${humanize(statusTab).toLowerCase()} orders.`
    } else if (canCreate) {
      message = 'Place your first order.'
    } else {
      message = 'No orders yet.'
    }
    return (
      <EmptyState
        icon={ShoppingCart}
        title="No orders"
        message={message}
        action={statusTab === 'ALL' && canCreate && (
          <Button variant="primary" icon={Plus} onClick={openCreate}>New order</Button>
        )}
      />
    )
  }

  // Loading, error, empty list or the table itself.
  const renderTable = () => {
    if (loading && (!data || error)) return <Loading label="Loading orders…" />
    if (error) return <LoadError error={error} onRetry={reload} what="orders" />
    if (visibleOrders.length === 0) return renderEmptyState()

    // Customers only see their own orders, so they get no Customer column.
    const columns = [{ label: 'Order' }]
    if (!isCustomer) columns.push({ label: 'Customer' })
    columns.push(
      { label: 'Items', num: true },
      { label: 'Total', num: true },
      { label: 'Status' },
      { label: 'Delivery' },
      { label: 'Date' },
      { label: '', width: 170 },
    )

    return (
      <>
        <Table columns={columns}>
          {visibleOrders.map((order) => (
            <tr key={order.id}>
              <td className="cell-strong">#{order.id}</td>
              {!isCustomer && <td>{order.customerid || <span className="faint">—</span>}</td>}
              <td className="num mono">{order.items?.length ?? 0}</td>
              <td className="num mono">{money(order.totalAmount)}</td>
              <td><StatusBadge status={order.status} /></td>
              <td style={{ fontSize: 12.5 }}>{order.deliveryboyid || <span className="faint">—</span>}</td>
              <td className="faint" style={{ fontSize: 12.5 }}>{dtTime(order.orderDate)}</td>
              <td>{renderRowActions(order)}</td>
            </tr>
          ))}
        </Table>
        {data?.mode === 'page' && (
          <Pager
            page={page}
            totalPages={data.totalPages}
            totalElements={data.totalElements}
            onPage={setPage}
            disabled={loading}
          />
        )}
      </>
    )
  }

  // Buttons at the bottom of the order dialog.
  const renderViewFooter = () => (
    <>
      {isAdmin && (
        <Button
          variant="danger"
          icon={Trash2}
          onClick={() => setConfirmAction({ kind: 'delete', order: viewedOrder })}
        >
          Delete
        </Button>
      )}
      <div className="spacer" />
      {canCancel(viewedOrder) && (
        <Button icon={Ban} onClick={() => setConfirmAction({ kind: 'cancel', order: viewedOrder })}>
          Cancel order
        </Button>
      )}
      {canManage && viewedOrder.status === 'PLACED' && (
        <Button
          variant="primary"
          icon={Check}
          onClick={() => acceptOrder(viewedOrder)}
          disabled={busyOrderId === viewedOrder.id}
        >
          Accept
        </Button>
      )}
      {canDeliver && viewedOrder.status === 'SHIPPED' && (
        <Button
          variant="primary"
          icon={PackageCheck}
          onClick={() => deliverOrder(viewedOrder)}
          disabled={busyOrderId === viewedOrder.id}
        >
          Mark delivered
        </Button>
      )}
    </>
  )

  // Shipment tracking inside the order dialog: loading text, "none yet" text or one box per shipment.
  const renderShipments = () => {
    if (shipments == null) return <p className="faint" style={{ fontSize: 13 }}>Loading…</p>
    if (shipments.length === 0) {
      return (
        <p className="faint" style={{ fontSize: 13, margin: 0 }}>
          No shipment yet — one is created when the order is confirmed.
        </p>
      )
    }
    return shipments.map((shipment) => (
      <div key={shipment.id} className="inline-note" style={{ marginBottom: 10 }}>
        <div className="row" style={{ justifyContent: 'space-between', marginBottom: 10, flexWrap: 'wrap' }}>
          <span>
            <strong className="mono">{shipment.trackingNumber}</strong>{' '}
            {shipment.carrier && <span className="faint">· {shipment.carrier}</span>}
          </span>
          <StatusBadge status={shipment.status} />
        </div>
        <Timeline events={shipment.trackingEvents} />
      </div>
    ))
  }

  // Text under the page title, for example "42 total orders" or "3 shipped orders".
  let summaryText
  if (data?.mode === 'page') {
    summaryText = `${num(data.totalElements)} total orders`
  } else {
    const statusWord = statusTab === 'ALL' ? '' : humanize(statusTab).toLowerCase() + ' '
    summaryText = `${num(visibleOrders.length)} ${statusWord}orders`
  }

  // Texts of the confirm dialog for the waiting cancel or delete.
  const isCancelConfirm = confirmAction?.kind === 'cancel'
  const confirmOrderId = confirmAction?.order.id
  let confirmMessage
  if (isCancelConfirm) {
    confirmMessage = `Cancel order #${confirmOrderId}? Reserved stock is released back to inventory.`
  } else {
    confirmMessage = `Delete order #${confirmOrderId}? Stock is released if the order is still active. `
      + 'This cannot be undone.'
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>{isCustomer ? 'My orders' : 'Orders'}</h2>
          <p>{summaryText}</p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={reload} disabled={loading}>Refresh</Button>
          {canCreate && <Button variant="primary" icon={Plus} onClick={openCreate}>New order</Button>}
        </div>
      </div>

      <div className="tabs" style={{ maxWidth: 720, marginBottom: 18, overflowX: 'auto' }}>
        {TABS.map((status) => {
          const count = tabCounts?.[status]
          return (
            <button
              key={status}
              className={statusTab === status ? 'active' : ''}
              onClick={() => selectTab(status)}
            >
              {status === 'ALL' ? 'All' : humanize(status)}{' '}
              {count != null && <span className="faint" style={{ fontSize: 11 }}>{count}</span>}
            </button>
          )
        })}
      </div>

      <Card noBody>
        {renderTable()}
      </Card>

      {/* View / manage order */}
      <Modal
        open={!!viewedOrder}
        onClose={closeView}
        size="lg"
        title={viewedOrder ? `Order #${viewedOrder.id}` : ''}
        footer={viewedOrder && renderViewFooter()}
      >
        {viewedOrder && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
            <div className="kpi-inline">
              <KV label="Status"><StatusBadge status={viewedOrder.status} /></KV>
              <KV label="Customer">{viewedOrder.customerid || '—'}</KV>
              <KV label="Placed">{dtTime(viewedOrder.orderDate)}</KV>
              <KV label="Total">
                <span style={{ fontWeight: 700 }}>{money(viewedOrder.totalAmount)}</span>
              </KV>
              {viewedOrder.deliveryboyid && <KV label="Delivery agent">{viewedOrder.deliveryboyid}</KV>}
            </div>
            {viewedOrder.shippingAddress && (
              <div className="row faint" style={{ fontSize: 13, alignItems: 'flex-start' }}>
                <MapPin size={15} style={{ marginTop: 2 }} />
                <span style={{ color: 'var(--text)' }}>{viewedOrder.shippingAddress}</span>
              </div>
            )}
            {viewedOrder.notes && <div className="inline-note">{viewedOrder.notes}</div>}

            <div>
              <SectionLabel>Line items</SectionLabel>
              {viewedOrder.items?.length ? (
                <Table columns={LINE_ITEM_COLUMNS}>
                  {viewedOrder.items.map((item, index) => (
                    <tr key={item.id ?? index}>
                      <td>{item.productName || `#${item.productId}`}</td>
                      <td className="num mono">{num(item.quantity)}</td>
                      <td className="num mono">{money(item.unitPrice)}</td>
                      <td className="num mono">{money(lineTotalOf(item))}</td>
                    </tr>
                  ))}
                </Table>
              ) : (
                <p className="faint" style={{ fontSize: 13 }}>No line items recorded.</p>
              )}
            </div>

            {canManage && viewedOrder.status === 'CONFIRMED' && (
              <div>
                <div className="field">
                  <label>
                    Hand over to delivery agent <span className="hint">(marks the order SHIPPED)</span>
                  </label>
                </div>
                <div className="row" style={{ gap: 8 }}>
                  <Input
                    list="agents"
                    placeholder="Delivery agent username, e.g. delivery"
                    value={deliveryAgentId}
                    onChange={(event) => setDeliveryAgentId(event.target.value)}
                  />
                  <datalist id="agents">
                    {deliveryAgents.map((agent) => (
                      <option key={agent.id} value={agent.id}>{agent.fullName}</option>
                    ))}
                  </datalist>
                  <Button
                    variant="primary"
                    icon={Truck}
                    onClick={shipOrder}
                    disabled={busyOrderId === viewedOrder.id}
                  >
                    Ship
                  </Button>
                </div>
              </div>
            )}

            {shipments !== 'hidden' && (
              <div>
                <SectionLabel>Shipment tracking</SectionLabel>
                {renderShipments()}
              </div>
            )}
          </div>
        )}
      </Modal>

      {/* Create order */}
      <Modal
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        size="lg"
        title="New order"
        footer={(
          <>
            <Button onClick={() => setCreateOpen(false)} disabled={placing}>Cancel</Button>
            <Button variant="primary" onClick={placeOrder} disabled={placing}>
              {placing ? 'Placing…' : `Place order · ${money(formTotal)}`}
            </Button>
          </>
        )}
      >
        <form onSubmit={placeOrder}>
          <SectionLabel>Items</SectionLabel>
          {form.lines.map((line, index) => (
            <div className="line-row" key={index}>
              <Select
                value={line.productId}
                onChange={(event) => updateLine(index, { productId: event.target.value })}
                style={{ flex: 1 }}
              >
                <option value="">Select product…</option>
                {products.map((product) => (
                  <option key={product.id} value={product.id}>{product.name} — {money(product.price)}</option>
                ))}
              </Select>
              <Input
                type="number"
                min="1"
                step="1"
                value={line.quantity}
                onChange={(event) => updateLine(index, { quantity: event.target.value })}
                style={{ width: 90 }}
                aria-label="Quantity"
              />
              <span className="mono faint" style={{ width: 96, textAlign: 'right', fontSize: 13 }}>
                {money(lineTotal(line))}
              </span>
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                onClick={() => removeLine(index)}
                disabled={form.lines.length === 1}
                style={{ color: 'var(--danger)' }}
                aria-label="Remove line"
              >
                <X size={15} />
              </Button>
            </div>
          ))}
          <Button variant="ghost" size="sm" icon={Plus} onClick={addLine} style={{ marginTop: 8 }}>
            Add item
          </Button>
          <div
            className="row"
            style={{ justifyContent: 'flex-end', marginTop: 4, fontSize: 15, fontWeight: 700 }}
          >
            Estimated total: <span style={{ marginLeft: 8 }}>{money(formTotal)}</span>
          </div>

          <div className="form-grid" style={{ marginTop: 14 }}>
            <Field label="Shipping address" full>
              <Textarea
                placeholder="Street, city, PIN"
                value={form.shippingAddress}
                onChange={(event) => updateForm({ shippingAddress: event.target.value })}
                required
              />
            </Field>
            {placesForOthers && (
              <Field label="Customer username" hint="optional — defaults to you">
                <Input
                  placeholder="customer"
                  value={form.customerid}
                  onChange={(event) => updateForm({ customerid: event.target.value })}
                />
              </Field>
            )}
            <Field label="Notes" full={!placesForOthers}>
              <Input value={form.notes} onChange={(event) => updateForm({ notes: event.target.value })} />
            </Field>
          </div>
          <p className="faint" style={{ fontSize: 12, margin: 0 }}>
            Prices are confirmed by the server and stock is reserved when the order is placed; if any item is
            unavailable nothing is ordered.
          </p>
        </form>
      </Modal>

      <ConfirmDialog
        open={!!confirmAction}
        onClose={() => setConfirmAction(null)}
        onConfirm={runConfirmedAction}
        busy={!!busyOrderId}
        title={isCancelConfirm ? 'Cancel order' : 'Delete order'}
        confirmText={isCancelConfirm ? 'Cancel order' : 'Delete'}
        message={confirmMessage}
      />
    </>
  )
}
