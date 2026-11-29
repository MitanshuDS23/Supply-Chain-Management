import { useEffect, useMemo, useState } from 'react'
import {
  Plus, ClipboardList, Eye, Send, CheckCircle2, PackageCheck, Ban, Pencil, X, RefreshCw, FileClock, Wallet,
  Truck, Bot,
} from 'lucide-react'
import {
  PurchaseOrders as PurchaseOrdersApi, Suppliers as SuppliersApi, Products as ProductsApi, errMsg, msgOf,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { ACCESS, AUTHZ, anyOf } from '../auth/roles.js'
import { useClampPage, useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea, Select, Pager, KV, SectionLabel, Stat,
  Loading, EmptyState, LoadError, Badge, StatusBadge, money, num, dt, dtTime, humanize, isoDate,
} from '../components/ui.jsx'

const STATUSES = [
  'DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'SENT', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CANCELLED',
]
const OPEN_STATUSES = ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'SENT', 'PARTIALLY_RECEIVED']
// Contract: CANCELLED only before anything was received.
const CANCELLABLE = ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'SENT']
const PAGE_SIZE = 15

const TABLE_COLUMNS = [
  { label: 'PO' },
  { label: 'Supplier' },
  { label: 'Status' },
  { label: 'Items', num: true },
  { label: 'Total', num: true },
  { label: 'Expected' },
  { label: 'Created' },
  { label: '', width: 170 },
]
const ITEM_COLUMNS = [
  { label: 'Product' },
  { label: 'Ordered', num: true },
  { label: 'Received', num: true },
  { label: 'Unit cost', num: true },
  { label: 'Line total', num: true },
]
const RECEIVE_COLUMNS = [
  { label: 'Product' },
  { label: 'Outstanding', num: true },
  { label: 'Receiving now', width: 130 },
]

// A fresh "New purchase order" form: delivery in a week and one empty line.
function newOrderForm() {
  return {
    supplierId: '',
    expectedDeliveryDate: isoDate(7),
    notes: '',
    lines: [{ productId: '', quantity: 1, unitCost: '' }],
  }
}

// Reads the answer of /purchase-orders/summary into { counts, openValue, total }.
// The exact field names of the backend are not fixed, so several spellings are accepted.
function parseSummary(summary) {
  if (!summary || typeof summary !== 'object') return null

  // Counts per status: a nested object, or numbers stored directly on the summary.
  let counts = summary.countsByStatus || summary.byStatus || summary.counts
  if (!counts || typeof counts !== 'object') {
    counts = {}
    for (const [key, value] of Object.entries(summary)) {
      if (STATUSES.includes(key) && typeof value === 'number') counts[key] = value
    }
  }

  const openValue = summary.openValue ?? summary.totalOpenValue ?? summary.openAmount
    ?? summary.openTotal ?? null

  // Total number of purchase orders; when it is not sent, add up the counts.
  let total = summary.total ?? summary.totalCount
  if (total == null) {
    total = 0
    for (const count of Object.values(counts)) {
      total += Number(count) || 0
    }
  }
  return { counts, openValue, total }
}

// Units of an order line that have not been received yet.
function outstandingQuantity(item) {
  return Math.max(0, (item.quantity || 0) - (item.receivedQuantity || 0))
}

// Total of one order line; worked out from cost and quantity when the backend did not send it.
function lineTotalOf(item) {
  return item.lineTotal ?? (item.unitCost || 0) * (item.quantity || 0)
}

// What is wrong with the purchase order form, as { title }; null when it is valid.
function findOrderFormProblem(form) {
  if (!form.supplierId) return { title: 'Choose a supplier' }
  const usedProducts = new Set()
  for (const line of form.lines) {
    // Lines without a product are ignored.
    if (!line.productId) continue
    const quantity = Number(line.quantity)
    if (!Number.isInteger(quantity) || quantity <= 0) {
      return { title: 'Quantities must be whole numbers greater than 0' }
    }
    if (line.unitCost !== '' && !(Number(line.unitCost) > 0)) {
      return { title: 'Unit cost must be greater than 0' }
    }
    if (usedProducts.has(line.productId)) return { title: 'Each product may appear only once' }
    usedProducts.add(line.productId)
  }
  if (usedProducts.size === 0) return { title: 'Add at least one item' }
  return null
}

// POST / PUT body of a purchase order. A line without a unit cost is sent without one.
function buildOrderBody(form) {
  const items = []
  for (const line of form.lines) {
    if (!line.productId) continue
    const item = { productId: Number(line.productId), quantity: Number(line.quantity) }
    if (line.unitCost !== '') item.unitCost = Number(line.unitCost)
    items.push(item)
  }
  return {
    supplierId: form.supplierId,
    expectedDeliveryDate: form.expectedDeliveryDate || null,
    notes: form.notes.trim() || null,
    items,
  }
}

// What is wrong with the entered receipt, as { title, detail }; null when it is valid.
function findReceiptProblem(order, quantities) {
  let receivedSomething = false
  for (const item of order.items || []) {
    const quantity = Number(quantities[item.productId] || 0)
    if (!Number.isInteger(quantity) || quantity < 0) return { title: 'Quantities must be whole numbers' }
    const outstanding = outstandingQuantity(item)
    if (quantity > outstanding) {
      const productName = item.productName || '#' + item.productId
      return { title: 'Too many units', detail: `${productName}: only ${outstanding} outstanding` }
    }
    if (quantity > 0) receivedSomething = true
  }
  if (!receivedSomething) return { title: 'Enter at least one received quantity' }
  return null
}

// Items of the "receive goods" request: only the products that were received now.
function buildReceiptItems(order, quantities) {
  const items = []
  for (const item of order.items || []) {
    const quantity = Number(quantities[item.productId] || 0)
    if (quantity > 0) items.push({ productId: item.productId, quantity })
  }
  return items
}

export default function PurchaseOrders() {
  const toast = useToast()
  const { can } = useAuth()
  const canProcure = can(AUTHZ.PROCUREMENT)
  const canApprove = can(AUTHZ.MANAGEMENT)
  const canReceive = can(anyOf(AUTHZ.PROCUREMENT, AUTHZ.WAREHOUSE))
  const canSeeSuppliers = can(ACCESS.suppliers)

  const [statusFilter, setStatusFilter] = useState('')
  const [supplierFilter, setSupplierFilter] = useState('')
  const [page, setPage] = useState(0)
  const [suppliers, setSuppliers] = useState([])
  const [products, setProducts] = useState([])
  const [summary, setSummary] = useState(null)
  // Purchase order shown in the detail dialog (null when closed).
  const [viewedOrder, setViewedOrder] = useState(null)
  // Create / edit dialog: null when closed, otherwise { mode: 'create' | 'edit', id, poNumber, data }.
  const [formModal, setFormModal] = useState(null)
  // "Receive goods" dialog: null when closed, otherwise { po, qty: { productId: quantity } }.
  const [receiving, setReceiving] = useState(null)
  const [orderToCancel, setOrderToCancel] = useState(null)
  const [busy, setBusy] = useState(false)

  const { data, loading, error, reload } = useLoader(
    () => PurchaseOrdersApi.list({ status: statusFilter, supplierId: supplierFilter, page, size: PAGE_SIZE }),
    [statusFilter, supplierFilter, page],
    { onError: (loadError) => toast.error('Failed to load purchase orders', errMsg(loadError)) },
  )
  useClampPage(data, page, setPage)

  const loadSummary = () => {
    return PurchaseOrdersApi.summary()
      .then((rawSummary) => setSummary(parseSummary(rawSummary)))
      .catch(() => setSummary(null))
  }

  useEffect(() => {
    loadSummary()
    if (canSeeSuppliers) {
      SuppliersApi.list()
        .then(setSuppliers)
        .catch(() => setSuppliers([]))
    }
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  const refreshAll = () => {
    reload()
    loadSummary()
  }

  const supplierName = (supplierId) => suppliers.find((supplier) => supplier.id === supplierId)?.name

  const counts = summary?.counts || {}
  // A count that is missing or not a number is taken as 0.
  const countOf = (status) => Number(counts[status]) || 0
  let openCount = 0
  for (const status of OPEN_STATUSES) {
    openCount += countOf(status)
  }

  // ---------- actions ----------
  // A late detail answer only updates the purchase order that is still on screen.
  const showFresh = (orderId, freshOrder) => {
    setViewedOrder((current) => (current?.id === orderId ? freshOrder : current))
  }

  // Runs one status change (submit, approve, send, receive, cancel). Returns true when it worked.
  const runAction = async (apiCall, order, successTitle) => {
    setBusy(true)
    try {
      const response = await apiCall()
      toast.success(successTitle, msgOf(response, order.poNumber))
      refreshAll()
      // Status changes answer { message, purchaseOrder }; if the order is not in the answer, fetch it.
      const answered = response?.purchaseOrder ?? response
      let freshOrder
      if (answered?.id === order.id) {
        freshOrder = answered
      } else {
        freshOrder = await PurchaseOrdersApi.get(order.id).catch(() => null)
      }
      if (freshOrder) showFresh(order.id, freshOrder)
      return true
    } catch (actionError) {
      toast.error('Action failed', errMsg(actionError))
      return false
    } finally {
      setBusy(false)
    }
  }

  const submitOrder = (order) => {
    return runAction(() => PurchaseOrdersApi.submit(order.id), order, 'Submitted for approval')
  }
  const approveOrder = (order) => {
    return runAction(() => PurchaseOrdersApi.approve(order.id), order, 'Purchase order approved')
  }
  const sendOrder = (order) => {
    return runAction(() => PurchaseOrdersApi.send(order.id), order, 'Sent to supplier')
  }

  const cancelOrder = async () => {
    const cancelled = await runAction(
      () => PurchaseOrdersApi.cancel(orderToCancel.id),
      orderToCancel,
      'Purchase order cancelled',
    )
    if (cancelled) setOrderToCancel(null)
  }

  const openView = async (order) => {
    setViewedOrder(order)
    try {
      showFresh(order.id, await PurchaseOrdersApi.get(order.id))
    } catch {
      // the copy from the list is fine
    }
  }

  // ---------- create / edit ----------
  // The products for the item dropdowns are loaded the first time a form opens.
  const ensureProducts = async () => {
    if (products.length) return
    try {
      const productPage = await ProductsApi.list(0, 500)
      setProducts(productPage.items)
    } catch (productsError) {
      toast.error('Could not load products', errMsg(productsError))
    }
  }

  const openCreate = () => {
    ensureProducts()
    setFormModal({ mode: 'create', data: newOrderForm() })
  }

  const openEdit = (order) => {
    ensureProducts()
    const deliveryDate = order.expectedDeliveryDate ? String(order.expectedDeliveryDate).slice(0, 10) : ''
    const lines = (order.items || []).map((item) => ({
      productId: String(item.productId),
      quantity: item.quantity,
      unitCost: item.unitCost ?? '',
    }))
    setFormModal({
      mode: 'edit',
      id: order.id,
      poNumber: order.poNumber,
      data: {
        supplierId: order.supplierId || '',
        expectedDeliveryDate: deliveryDate,
        notes: order.notes || '',
        lines,
      },
    })
  }

  // Merge changed fields into the form of the open dialog.
  const updateForm = (changes) => {
    setFormModal((current) => ({ ...current, data: { ...current.data, ...changes } }))
  }

  const updateLine = (lineIndex, changes) => {
    setFormModal((current) => ({
      ...current,
      data: {
        ...current.data,
        lines: current.data.lines.map((line, index) => (index === lineIndex ? { ...line, ...changes } : line)),
      },
    }))
  }

  const addLine = () => {
    updateForm({ lines: [...formModal.data.lines, { productId: '', quantity: 1, unitCost: '' }] })
  }

  const removeLine = (lineIndex) => {
    updateForm({ lines: formModal.data.lines.filter((_line, index) => index !== lineIndex) })
  }

  const productPrice = (productId) => {
    const product = products.find((item) => String(item.id) === String(productId))
    return product?.price
  }

  // Cost of one form line; an empty unit cost means the product price is used.
  const lineCost = (line) => {
    let unitCost
    if (line.unitCost === '') {
      unitCost = productPrice(line.productId) || 0
    } else {
      unitCost = Number(line.unitCost)
    }
    return unitCost * (Number(line.quantity) || 0)
  }

  let formTotal = 0
  if (formModal) {
    for (const line of formModal.data.lines) {
      formTotal += lineCost(line)
    }
  }

  // Products for the item dropdowns: those of the chosen supplier first, then by name.
  const sortedProducts = useMemo(() => {
    const chosenSupplierId = formModal?.data.supplierId
    return [...products].sort((a, b) => {
      const aIsFromSupplier = a.supplierId === chosenSupplierId
      const bIsFromSupplier = b.supplierId === chosenSupplierId
      if (aIsFromSupplier !== bIsFromSupplier) return aIsFromSupplier ? -1 : 1
      return String(a.name).localeCompare(String(b.name))
    })
  }, [products, formModal?.data.supplierId])

  const saveForm = async (event) => {
    event?.preventDefault()
    const form = formModal.data
    const isCreate = formModal.mode === 'create'

    const problem = findOrderFormProblem(form)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const body = buildOrderBody(form)

    setBusy(true)
    try {
      let response
      if (isCreate) {
        response = await PurchaseOrdersApi.create(body)
      } else {
        response = await PurchaseOrdersApi.update(formModal.id, body)
      }
      // The answer is { message, purchaseOrder } or the purchase order itself.
      const savedOrder = response?.purchaseOrder ?? response
      let detail = msgOf(response)
      if (savedOrder?.poNumber) detail = `${savedOrder.poNumber} · ${humanize(savedOrder.status)}`
      toast.success(isCreate ? 'Purchase order created' : 'Purchase order updated', detail)
      setFormModal(null)
      refreshAll()
      if (!isCreate && savedOrder?.id) showFresh(formModal.id, savedOrder)
    } catch (saveError) {
      toast.error('Save failed', errMsg(saveError))
    } finally {
      setBusy(false)
    }
  }

  // ---------- receive ----------
  const openReceive = (order) => {
    // Start with everything that is still outstanding.
    const quantities = {}
    for (const item of order.items || []) {
      quantities[item.productId] = outstandingQuantity(item)
    }
    setReceiving({ po: order, qty: quantities })
  }

  const setReceivedQuantity = (productId, value) => {
    setReceiving({ ...receiving, qty: { ...receiving.qty, [productId]: value } })
  }

  const saveReceipt = async () => {
    const order = receiving.po
    const problem = findReceiptProblem(order, receiving.qty)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const items = buildReceiptItems(order, receiving.qty)
    const received = await runAction(() => PurchaseOrdersApi.receive(order.id, items), order, 'Goods received')
    if (received) setReceiving(null)
  }

  // The buttons for what the user may do with a purchase order in its current status.
  // compact = icon buttons for a table row; otherwise normal buttons for the dialog footer.
  const renderActions = (order, compact) => {
    const status = order.status
    const actions = []
    if (canProcure && status === 'DRAFT') {
      actions.push({ icon: <Pencil size={15} />, title: 'Edit', onClick: () => openEdit(order) })
      actions.push({
        icon: <Send size={15} />,
        title: 'Submit for approval',
        onClick: () => submitOrder(order),
        variant: 'primary',
      })
    }
    if (canApprove && status === 'PENDING_APPROVAL') {
      actions.push({
        icon: <CheckCircle2 size={15} />,
        title: 'Approve',
        onClick: () => approveOrder(order),
        variant: 'primary',
      })
    }
    if (canProcure && status === 'APPROVED') {
      actions.push({
        icon: <Truck size={15} />,
        title: 'Send to supplier',
        onClick: () => sendOrder(order),
        variant: 'primary',
      })
    }
    if (canReceive && (status === 'SENT' || status === 'PARTIALLY_RECEIVED')) {
      actions.push({
        icon: <PackageCheck size={15} />,
        title: 'Receive goods',
        onClick: () => openReceive(order),
        variant: 'primary',
      })
    }
    if (canProcure && CANCELLABLE.includes(status)) {
      actions.push({ icon: <Ban size={15} />, title: 'Cancel', onClick: () => setOrderToCancel(order) })
    }

    return actions.map((action) => {
      if (compact) {
        return (
          <Button
            key={action.title}
            variant="ghost"
            size="sm"
            className="btn-icon"
            title={action.title}
            onClick={action.onClick}
            disabled={busy}
          >
            {action.icon}
          </Button>
        )
      }
      return (
        <Button
          key={action.title}
          variant={action.variant || 'default'}
          onClick={action.onClick}
          disabled={busy}
        >
          {action.icon}{action.title}
        </Button>
      )
    })
  }

  // Small line under the PO number: who or what created it.
  const renderCreatedBy = (order) => {
    if (order.autoGenerated) {
      return (
        <span className="row" style={{ gap: 4, display: 'inline-flex' }}>
          <Bot size={12} /> auto-generated
        </span>
      )
    }
    if (order.createdBy) return `by ${order.createdBy}`
    return ''
  }

  const renderEmptyState = () => {
    const isFiltered = Boolean(statusFilter || supplierFilter)
    return (
      <EmptyState
        icon={ClipboardList}
        title="No purchase orders"
        message={isFiltered
          ? 'Try adjusting the filters.'
          : 'Purchase orders appear here when raised manually or automatically on low stock.'}
        action={canProcure && !isFiltered && (
          <Button variant="primary" icon={Plus} onClick={openCreate}>New purchase order</Button>
        )}
      />
    )
  }

  // Loading, error, empty list or the table itself.
  const renderTable = () => {
    if (loading && (!data || error)) return <Loading label="Loading purchase orders…" />
    if (error) return <LoadError error={error} onRetry={reload} what="purchase orders" />
    if (!data?.items.length) return renderEmptyState()
    return (
      <>
        <Table columns={TABLE_COLUMNS}>
          {data.items.map((order) => (
            <tr key={order.id}>
              <td>
                <div className="cell-strong mono">{order.poNumber || `#${order.id}`}</div>
                <div className="cell-sub">{renderCreatedBy(order)}</div>
              </td>
              <td>
                {order.supplierName || supplierName(order.supplierId) || order.supplierId}
                <div className="cell-sub">{order.supplierId}</div>
              </td>
              <td><StatusBadge status={order.status} /></td>
              <td className="num mono">{order.items?.length ?? 0}</td>
              <td className="num mono">{money(order.totalAmount)}</td>
              <td className="faint" style={{ fontSize: 12.5 }}>{dt(order.expectedDeliveryDate)}</td>
              <td className="faint" style={{ fontSize: 12.5 }}>{dt(order.createdAt)}</td>
              <td>
                <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
                  {renderActions(order, true)}
                  <Button
                    variant="ghost"
                    size="sm"
                    className="btn-icon"
                    title="View"
                    onClick={() => openView(order)}
                  >
                    <Eye size={15} />
                  </Button>
                </div>
              </td>
            </tr>
          ))}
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

  // One line of the create / edit form: product, quantity, unit cost, line cost and a remove button.
  const renderFormLine = (line, index) => {
    const form = formModal.data
    const price = productPrice(line.productId)
    return (
      <div className="line-row" key={index}>
        <Select
          value={line.productId}
          onChange={(event) => updateLine(index, { productId: event.target.value })}
          style={{ flex: 1 }}
        >
          <option value="">Select product…</option>
          {sortedProducts.map((product) => {
            const star = product.supplierId === form.supplierId ? ' ★' : ''
            return (
              <option key={product.id} value={product.id}>
                {product.name}{star} — {money(product.price)}
              </option>
            )
          })}
        </Select>
        <Input
          type="number"
          min="1"
          step="1"
          value={line.quantity}
          onChange={(event) => updateLine(index, { quantity: event.target.value })}
          style={{ width: 84 }}
          aria-label="Quantity"
        />
        <Input
          type="number"
          min="0.01"
          step="0.01"
          placeholder={price != null ? `${price}` : 'Unit cost'}
          value={line.unitCost}
          onChange={(event) => updateLine(index, { unitCost: event.target.value })}
          style={{ width: 110 }}
          aria-label="Unit cost"
          title="Unit cost (defaults to the product price)"
        />
        <span className="mono faint" style={{ width: 92, textAlign: 'right', fontSize: 13 }}>
          {money(lineCost(line))}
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
    )
  }

  // The form inside the create / edit dialog.
  const renderForm = () => {
    const form = formModal.data
    return (
      <form onSubmit={saveForm}>
        <div className="form-grid">
          <Field label="Supplier">
            {canSeeSuppliers ? (
              <Select
                value={form.supplierId}
                onChange={(event) => updateForm({ supplierId: event.target.value })}
                required
              >
                <option value="">Select supplier…</option>
                {suppliers.map((supplier) => (
                  <option key={supplier.id} value={supplier.id}>{supplier.name} ({supplier.id})</option>
                ))}
              </Select>
            ) : (
              <Input
                value={form.supplierId}
                placeholder="SUP-1001"
                onChange={(event) => updateForm({ supplierId: event.target.value })}
              />
            )}
          </Field>
          <Field label="Expected delivery">
            <Input
              type="date"
              value={form.expectedDeliveryDate}
              min={isoDate(0)}
              onChange={(event) => updateForm({ expectedDeliveryDate: event.target.value })}
            />
          </Field>
        </div>
        <SectionLabel>Items</SectionLabel>
        {form.lines.map(renderFormLine)}
        <Button variant="ghost" size="sm" icon={Plus} onClick={addLine} style={{ marginTop: 8 }}>
          Add item
        </Button>
        <Field label="Notes" full>
          <Textarea value={form.notes} onChange={(event) => updateForm({ notes: event.target.value })} />
        </Field>
        <p className="faint" style={{ fontSize: 12, margin: 0 }}>
          ★ = supplied by the selected supplier. Leave unit cost empty to use the product price. New orders
          start as DRAFT.
        </p>
      </form>
    )
  }

  const isCreateForm = formModal?.mode === 'create'
  let saveButtonText = 'Saving…'
  if (!busy) saveButtonText = `${isCreateForm ? 'Create draft' : 'Save draft'} · ${money(formTotal)}`

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Purchase orders</h2>
          <p>
            {data ? `${num(data.totalElements)} purchase orders` : 'Supplier purchase orders'}
            {!canProcure && !canReceive && ' · read-only'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={refreshAll} disabled={loading}>Refresh</Button>
          {canProcure && (
            <Button variant="primary" icon={Plus} onClick={openCreate}>New purchase order</Button>
          )}
        </div>
      </div>

      {summary && (
        <div className="stat-grid">
          <Stat
            icon={ClipboardList}
            tone="primary"
            label="Open purchase orders"
            value={num(openCount)}
            foot={`${num(summary.total)} in total`}
          />
          <Stat
            icon={FileClock}
            tone="warning"
            label="Awaiting approval"
            value={num(counts.PENDING_APPROVAL || 0)}
            foot={`${num(counts.DRAFT || 0)} drafts`}
          />
          <Stat
            icon={Truck}
            tone="info"
            label="Awaiting delivery"
            value={num(countOf('SENT') + countOf('PARTIALLY_RECEIVED'))}
            foot={`${num(counts.PARTIALLY_RECEIVED || 0)} partially received`}
          />
          <Stat
            icon={Wallet}
            tone="success"
            label="Open value"
            value={money(summary.openValue)}
            foot={`${num(counts.RECEIVED || 0)} received`}
          />
        </div>
      )}

      <div className="toolbar">
        <Select
          value={statusFilter}
          onChange={(event) => {
            setStatusFilter(event.target.value)
            setPage(0)
          }}
          style={{ maxWidth: 220 }}
        >
          <option value="">All statuses</option>
          {STATUSES.map((status) => (
            <option key={status} value={status}>
              {humanize(status)}
              {counts[status] != null ? ` (${counts[status]})` : ''}
            </option>
          ))}
        </Select>
        {canSeeSuppliers && (
          <Select
            value={supplierFilter}
            onChange={(event) => {
              setSupplierFilter(event.target.value)
              setPage(0)
            }}
            style={{ maxWidth: 240 }}
          >
            <option value="">All suppliers</option>
            {suppliers.map((supplier) => (
              <option key={supplier.id} value={supplier.id}>{supplier.name}</option>
            ))}
          </Select>
        )}
      </div>

      <Card noBody>
        {renderTable()}
      </Card>

      {/* View */}
      <Modal
        open={!!viewedOrder}
        onClose={() => setViewedOrder(null)}
        size="lg"
        title={viewedOrder ? `Purchase order ${viewedOrder.poNumber || '#' + viewedOrder.id}` : ''}
        footer={viewedOrder && (
          <>
            <Button onClick={() => setViewedOrder(null)}>Close</Button>
            <div className="spacer" />
            {renderActions(viewedOrder, false)}
          </>
        )}
      >
        {viewedOrder && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
            <div className="kpi-inline">
              <KV label="Status"><StatusBadge status={viewedOrder.status} /></KV>
              <KV label="Supplier">
                {viewedOrder.supplierName || supplierName(viewedOrder.supplierId) || viewedOrder.supplierId}
              </KV>
              <KV label="Expected delivery">{dt(viewedOrder.expectedDeliveryDate)}</KV>
              <KV label="Total">
                <span style={{ fontWeight: 700 }}>{money(viewedOrder.totalAmount)}</span>
              </KV>
            </div>
            <div className="kpi-inline">
              <KV label="Created">
                {dtTime(viewedOrder.createdAt)}
                {viewedOrder.createdBy ? ` · ${viewedOrder.createdBy}` : ''}
              </KV>
              {viewedOrder.approvedBy && <KV label="Approved by">{viewedOrder.approvedBy}</KV>}
              <KV label="Updated">{dtTime(viewedOrder.updatedAt)}</KV>
              {viewedOrder.autoGenerated && (
                <KV label="Origin"><Badge tone="info">Auto-generated (low stock)</Badge></KV>
              )}
            </div>
            {viewedOrder.notes && <div className="inline-note">{viewedOrder.notes}</div>}
            <div>
              <SectionLabel>Items</SectionLabel>
              <Table columns={ITEM_COLUMNS}>
                {(viewedOrder.items || []).map((item, index) => {
                  const fullyReceived = (item.receivedQuantity || 0) >= item.quantity
                  return (
                    <tr key={item.id ?? index}>
                      <td>
                        {item.productName || `#${item.productId}`}
                        <div className="cell-sub">#{item.productId}</div>
                      </td>
                      <td className="num mono">{num(item.quantity)}</td>
                      <td
                        className="num mono"
                        style={{ color: fullyReceived ? 'var(--success)' : undefined }}
                      >
                        {num(item.receivedQuantity || 0)}
                      </td>
                      <td className="num mono">{money(item.unitCost)}</td>
                      <td className="num mono">{money(lineTotalOf(item))}</td>
                    </tr>
                  )
                })}
              </Table>
            </div>
          </div>
        )}
      </Modal>

      {/* Create / edit */}
      <Modal
        open={!!formModal}
        onClose={() => setFormModal(null)}
        size="lg"
        title={isCreateForm ? 'New purchase order' : `Edit ${formModal?.poNumber || 'draft'}`}
        footer={(
          <>
            <Button onClick={() => setFormModal(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" onClick={saveForm} disabled={busy}>{saveButtonText}</Button>
          </>
        )}
      >
        {formModal && renderForm()}
      </Modal>

      {/* Receive */}
      <Modal
        open={!!receiving}
        onClose={() => setReceiving(null)}
        title={receiving ? `Receive goods · ${receiving.po.poNumber || '#' + receiving.po.id}` : ''}
        footer={(
          <>
            <Button onClick={() => setReceiving(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" icon={PackageCheck} onClick={saveReceipt} disabled={busy}>
              {busy ? 'Saving…' : 'Record receipt'}
            </Button>
          </>
        )}
      >
        {receiving && (
          <>
            <Table columns={RECEIVE_COLUMNS}>
              {(receiving.po.items || []).map((item) => {
                const outstanding = outstandingQuantity(item)
                return (
                  <tr key={item.productId}>
                    <td>
                      {item.productName || `#${item.productId}`}
                      <div className="cell-sub">
                        {num(item.receivedQuantity || 0)} of {num(item.quantity)} received
                      </div>
                    </td>
                    <td className="num mono">{num(outstanding)}</td>
                    <td>
                      <Input
                        type="number"
                        min="0"
                        max={outstanding}
                        step="1"
                        disabled={outstanding === 0}
                        value={receiving.qty[item.productId] ?? 0}
                        onChange={(event) => setReceivedQuantity(item.productId, event.target.value)}
                      />
                    </td>
                  </tr>
                )
              })}
            </Table>
            <p className="faint" style={{ fontSize: 12, margin: '12px 0 0' }}>
              Received units are added to inventory; the order becomes PARTIALLY_RECEIVED or RECEIVED.
            </p>
          </>
        )}
      </Modal>

      <ConfirmDialog
        open={!!orderToCancel}
        onClose={() => setOrderToCancel(null)}
        busy={busy}
        confirmText="Cancel PO"
        onConfirm={cancelOrder}
        title="Cancel purchase order"
        message={`Cancel ${orderToCancel?.poNumber || 'this purchase order'}? This cannot be undone.`}
      />
    </>
  )
}
