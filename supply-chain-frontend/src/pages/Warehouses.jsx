import { useEffect, useMemo, useRef, useState } from 'react'
import {
  Plus, Building2, Pencil, Ban, Boxes, RefreshCw, ArrowLeftRight, PackagePlus, PackageMinus, SlidersHorizontal,
  Send, CheckCircle2, XCircle, MapPin, User, MoveRight,
} from 'lucide-react'
import {
  Warehouses as WarehousesApi, Transfers as TransfersApi, Products as ProductsApi, errMsg, msgOf,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import { useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, Drawer, ConfirmDialog, Field, Input, Textarea, Select, KV, SectionLabel,
  ProgressBar, Loading, EmptyState, LoadError, Badge, StatusBadge, num, pct, dt, dtTime, humanize,
} from '../components/ui.jsx'

const TRANSFER_STATUSES = ['REQUESTED', 'IN_TRANSIT', 'COMPLETED', 'CANCELLED']
const EMPTY_WAREHOUSE = {
  code: '',
  name: '',
  address: '',
  city: '',
  country: 'India',
  capacity: '',
  managerUsername: '',
  active: true,
}
// The stock operations of the stock drawer.
const STOCK_OPERATIONS = {
  receive: { title: 'Receive stock', icon: PackagePlus, successTitle: 'Stock received' },
  pick: { title: 'Pick stock', icon: PackageMinus, successTitle: 'Stock picked' },
  adjust: { title: 'Adjust stock', icon: SlidersHorizontal, successTitle: 'Stock adjusted' },
}
const WAREHOUSE_CODE_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_-]{1,31}$/

const TRANSFER_COLUMNS = [
  { label: 'Transfer' },
  { label: 'Product' },
  { label: 'Route' },
  { label: 'Qty', num: true },
  { label: 'Status' },
  { label: 'Timeline' },
  { label: '', width: 120 },
]

// Utilization in percent: the value of the backend, else used / capacity, else null (unknown).
function utilizationPercent(utilization) {
  if (utilization?.utilizationPercent != null) return Number(utilization.utilizationPercent)
  if (utilization?.capacity) return (Number(utilization.used || 0) / Number(utilization.capacity)) * 100
  return null
}

// The filled-in address parts joined with commas; "—" when there are none.
function addressText(warehouse) {
  return [warehouse.address, warehouse.city, warehouse.country].filter(Boolean).join(', ') || '—'
}

// What is wrong with the warehouse form, as { title }; null when it is valid.
function findWarehouseProblem(form) {
  if (!form.code.trim() || !form.name.trim()) return { title: 'Code and name are required' }
  if (!WAREHOUSE_CODE_PATTERN.test(form.code.trim())) {
    return { title: "Code must be 2-32 characters: letters, digits, '-' or '_'" }
  }
  const capacity = Number(form.capacity)
  if (!Number.isInteger(capacity) || !(capacity > 0)) {
    return { title: 'Capacity must be a whole number greater than 0' }
  }
  return null
}

// POST / PUT body of a warehouse.
// Create: an empty optional field is sent as null. Edit: '' clears the field (null would mean "unchanged").
function buildWarehouseBody(form, mode) {
  const isEdit = mode === 'edit'
  const optionalText = (value) => {
    const text = value.trim()
    if (isEdit) return text
    return text || null
  }
  const body = {
    code: form.code.trim().toUpperCase(),
    name: form.name.trim(),
    address: optionalText(form.address),
    city: optionalText(form.city),
    country: optionalText(form.country),
    capacity: Number(form.capacity),
    managerUsername: optionalText(form.managerUsername),
  }
  if (isEdit) body.active = !!form.active
  return body
}

// What is wrong with a stock operation, as { title, detail }; null when it is valid.
// `stock` is the stock of the open warehouse; a pick may not take more than it has.
function findOperationProblem(operation, stock) {
  const productId = Number(operation.productId)
  const quantity = Number(operation.quantity)
  if (!productId) return { title: 'Choose a product' }
  if (operation.kind === 'adjust') {
    if (operation.quantity === '' || !Number.isInteger(quantity) || quantity < 0) {
      return { title: 'Enter the counted quantity (0 or more)' }
    }
    if (!operation.reason.trim()) return { title: 'A reason is required' }
  } else if (!Number.isInteger(quantity) || quantity <= 0) {
    return { title: 'Enter a whole quantity greater than 0' }
  }
  if (operation.kind === 'pick') {
    const stockRow = stock?.find((row) => row.productId === productId)
    const available = stockRow?.quantity ?? 0
    if (quantity > available) {
      return { title: 'Insufficient stock', detail: `Only ${available} in this warehouse` }
    }
  }
  return null
}

// Request body of a stock operation; every kind sends its own fields.
function buildOperationBody(operation) {
  const productId = Number(operation.productId)
  const quantity = Number(operation.quantity)
  if (operation.kind === 'receive') {
    return { productId, quantity, binLocation: operation.binLocation.trim() || null }
  }
  if (operation.kind === 'pick') return { productId, quantity }
  return { productId, quantity, reason: operation.reason.trim() }
}

// What is wrong with the transfer form, as { title, detail }; null when it is valid.
function findTransferProblem(form, availableAtSource) {
  const quantity = Number(form.quantity)
  if (!form.sourceWarehouseId || !form.destinationWarehouseId) {
    return { title: 'Choose source and destination' }
  }
  if (form.sourceWarehouseId === form.destinationWarehouseId) {
    return { title: 'Source and destination must differ' }
  }
  if (!form.productId) return { title: 'Choose a product' }
  if (!Number.isInteger(quantity) || quantity <= 0) return { title: 'Enter a whole quantity greater than 0' }
  if (quantity > availableAtSource) {
    return { title: 'Insufficient stock', detail: `Only ${availableAtSource} available at the source` }
  }
  return null
}

// POST body for a new stock transfer.
function buildTransferBody(form) {
  return {
    sourceWarehouseId: Number(form.sourceWarehouseId),
    destinationWarehouseId: Number(form.destinationWarehouseId),
    productId: Number(form.productId),
    quantity: Number(form.quantity),
    notes: form.notes.trim() || null,
  }
}

export default function Warehouses() {
  const toast = useToast()
  const { can } = useAuth()
  const canManageSites = can(AUTHZ.MANAGEMENT)
  const canOperate = can(AUTHZ.WAREHOUSE)

  const [activeTab, setActiveTab] = useState('warehouses')
  const [showInactive, setShowInactive] = useState(false)
  // warehouse id -> utilization numbers
  const [utilizationById, setUtilizationById] = useState({})
  // Create / edit dialog: null when closed, otherwise { mode: 'create' | 'edit', id, data }.
  const [formModal, setFormModal] = useState(null)
  const [warehouseToDeactivate, setWarehouseToDeactivate] = useState(null)
  const [busy, setBusy] = useState(false)
  // Warehouse shown in the stock drawer (null when closed) and its stock (null while loading).
  const [openWarehouse, setOpenWarehouse] = useState(null)
  const [warehouseStock, setWarehouseStock] = useState(null)
  // Stock operation dialog: null when closed, otherwise { kind, productId, quantity, binLocation, reason }.
  const [stockOperation, setStockOperation] = useState(null)
  const [products, setProducts] = useState([])
  const [transferStatusFilter, setTransferStatusFilter] = useState('')
  const [transferForm, setTransferForm] = useState(null)
  const [sourceStock, setSourceStock] = useState([])
  const [transferToCancel, setTransferToCancel] = useState(null)
  // The warehouse whose stock was requested last: a slow answer for an earlier one must not win.
  const stockRequestFor = useRef(null)
  const sourceStockRequestFor = useRef(null)

  const warehouseLoader = useLoader(
    () => WarehousesApi.list(!showInactive),
    [showInactive],
    { onError: (error) => toast.error('Failed to load warehouses', errMsg(error)) },
  )
  const warehouses = useMemo(() => warehouseLoader.data || [], [warehouseLoader.data])

  // Transfers are only loaded while their tab is open.
  const loadTransfers = () => {
    if (activeTab !== 'transfers') return Promise.resolve(null)
    return TransfersApi.list(transferStatusFilter)
  }
  const transferLoader = useLoader(
    loadTransfers,
    [activeTab, transferStatusFilter],
    { onError: (error) => toast.error('Failed to load transfers', errMsg(error)) },
  )

  // Load the utilization of every warehouse; one whose request fails is simply left out.
  const loadUtilization = async (list) => {
    const results = await Promise.allSettled(list.map((warehouse) => WarehousesApi.utilization(warehouse.id)))
    const byId = {}
    results.forEach((result, index) => {
      if (result.status === 'fulfilled') byId[list[index].id] = result.value
    })
    setUtilizationById(byId)
  }

  useEffect(() => {
    if (warehouses.length) loadUtilization(warehouses)
  }, [warehouseLoader.data]) // eslint-disable-line react-hooks/exhaustive-deps

  // Warehouse code for the route of a transfer; "#id" when the warehouse is not in the list.
  const warehouseLabel = (warehouseId) => {
    const warehouse = warehouses.find((item) => item.id === warehouseId)
    return warehouse ? `${warehouse.code}` : `#${warehouseId}`
  }

  const refresh = () => {
    warehouseLoader.reload()
    if (activeTab === 'transfers') transferLoader.reload()
  }

  // ---------- warehouse create / edit / deactivate ----------
  const openCreate = () => setFormModal({ mode: 'create', data: { ...EMPTY_WAREHOUSE } })

  const openEdit = (warehouse) => {
    setFormModal({
      mode: 'edit',
      id: warehouse.id,
      // Empty values become '' so the inputs always have a value.
      data: {
        ...EMPTY_WAREHOUSE,
        ...warehouse,
        capacity: warehouse.capacity ?? '',
        address: warehouse.address || '',
        city: warehouse.city || '',
        country: warehouse.country || '',
        managerUsername: warehouse.managerUsername || '',
        active: warehouse.active !== false,
      },
    })
  }

  // Merge changed fields into the form of the open dialog.
  const updateForm = (changes) => {
    setFormModal((current) => ({ ...current, data: { ...current.data, ...changes } }))
  }

  const saveForm = async (event) => {
    event?.preventDefault()
    const form = formModal.data
    const isCreate = formModal.mode === 'create'

    const problem = findWarehouseProblem(form)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const body = buildWarehouseBody(form, formModal.mode)

    setBusy(true)
    try {
      let response
      if (isCreate) {
        response = await WarehousesApi.create(body)
      } else {
        response = await WarehousesApi.update(formModal.id, body)
      }
      toast.success(isCreate ? 'Warehouse created' : 'Warehouse updated', msgOf(response, body.code))
      setFormModal(null)
      warehouseLoader.reload()
    } catch (error) {
      toast.error('Save failed', errMsg(error))
    } finally {
      setBusy(false)
    }
  }

  const deactivateWarehouse = async () => {
    setBusy(true)
    try {
      const response = await WarehousesApi.remove(warehouseToDeactivate.id)
      toast.success('Warehouse deactivated', msgOf(response, warehouseToDeactivate.code))
      setWarehouseToDeactivate(null)
      warehouseLoader.reload()
    } catch (error) {
      toast.error('Could not deactivate', errMsg(error))
    } finally {
      setBusy(false)
    }
  }

  // ---------- stock drawer ----------
  // Load the stock and the utilization of one warehouse for the drawer.
  const loadStock = async (warehouse) => {
    stockRequestFor.current = warehouse.id
    setWarehouseStock(null)
    const [stockResult, utilizationResult] = await Promise.allSettled([
      WarehousesApi.stock(warehouse.id),
      WarehousesApi.utilization(warehouse.id),
    ])
    if (utilizationResult.status === 'fulfilled') {
      setUtilizationById((current) => ({ ...current, [warehouse.id]: utilizationResult.value }))
    }
    // Another warehouse was opened in the meantime: drop this answer.
    if (stockRequestFor.current !== warehouse.id) return
    if (stockResult.status === 'fulfilled') {
      setWarehouseStock(stockResult.value)
    } else {
      setWarehouseStock([])
      toast.error('Could not load stock', errMsg(stockResult.reason))
    }
  }

  const openStock = (warehouse) => {
    setOpenWarehouse(warehouse)
    loadStock(warehouse)
  }

  const closeDrawer = () => {
    setOpenWarehouse(null)
    setStockOperation(null)
  }

  // The product list for "Receive" is loaded the first time it is needed.
  const ensureProducts = async () => {
    if (products.length) return
    try {
      const productPage = await ProductsApi.list(0, 500)
      setProducts(productPage.items)
    } catch {
      setProducts([])
    }
  }

  // Open the stock operation dialog; when it is started from a stock row, that product is filled in.
  const openOperation = (kind, stockRow) => {
    if (kind === 'receive') ensureProducts()
    setStockOperation({
      kind,
      productId: stockRow ? String(stockRow.productId) : '',
      // An adjustment starts from the current count.
      quantity: kind === 'adjust' && stockRow ? String(stockRow.quantity) : '',
      binLocation: stockRow?.binLocation || '',
      reason: '',
    })
  }

  const updateOperation = (changes) => setStockOperation({ ...stockOperation, ...changes })

  const saveOperation = async () => {
    const problem = findOperationProblem(stockOperation, warehouseStock)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const body = buildOperationBody(stockOperation)

    setBusy(true)
    try {
      const response = await WarehousesApi[stockOperation.kind](openWarehouse.id, body)
      toast.success(STOCK_OPERATIONS[stockOperation.kind].successTitle, msgOf(response))
      setStockOperation(null)
      loadStock(openWarehouse)
    } catch (error) {
      toast.error('Stock operation failed', errMsg(error))
    } finally {
      setBusy(false)
    }
  }

  // ---------- transfers ----------
  const activeWarehouses = useMemo(() => {
    return warehouses.filter((warehouse) => warehouse.active !== false)
  }, [warehouses])

  // Load the stock of the chosen source warehouse; it fills the product list of the transfer form.
  const loadSourceStock = (warehouseId) => {
    const key = warehouseId ? String(warehouseId) : ''
    sourceStockRequestFor.current = key
    setSourceStock([])
    if (!key) return
    WarehousesApi.stock(key)
      .then((stock) => {
        if (sourceStockRequestFor.current === key) setSourceStock(stock)
      })
      .catch(() => {
        if (sourceStockRequestFor.current === key) setSourceStock([])
      })
  }

  const openTransfer = (sourceId = '') => {
    setTransferForm({
      sourceWarehouseId: sourceId ? String(sourceId) : '',
      destinationWarehouseId: '',
      productId: '',
      quantity: '',
      notes: '',
    })
    loadSourceStock(sourceId)
  }

  const updateTransfer = (changes) => setTransferForm((current) => ({ ...current, ...changes }))

  // A new source warehouse has other stock, so the product and the destination are cleared.
  const pickSource = (warehouseId) => {
    updateTransfer({ sourceWarehouseId: warehouseId, productId: '', destinationWarehouseId: '' })
    loadSourceStock(warehouseId)
  }

  // Units of the chosen product that the source warehouse has.
  const sourceRow = sourceStock.find((row) => String(row.productId) === String(transferForm?.productId))
  const availableAtSource = sourceRow?.quantity ?? 0

  const saveTransfer = async () => {
    const problem = findTransferProblem(transferForm, availableAtSource)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    setBusy(true)
    try {
      const response = await TransfersApi.create(buildTransferBody(transferForm))
      // The answer is { message, transfer } or the transfer itself.
      const transfer = response?.transfer ?? response
      toast.success('Transfer requested', transfer?.transferNumber || msgOf(response))
      setTransferForm(null)
      if (activeTab === 'transfers') {
        transferLoader.reload()
      } else {
        setActiveTab('transfers')
      }
      if (openWarehouse) loadStock(openWarehouse)
    } catch (error) {
      toast.error('Transfer failed', errMsg(error))
    } finally {
      setBusy(false)
    }
  }

  // Runs one status change of a transfer (dispatch, complete, cancel). Returns true when it worked.
  const runTransferAction = async (apiCall, transfer, successTitle) => {
    setBusy(true)
    try {
      const response = await apiCall()
      toast.success(successTitle, msgOf(response, transfer.transferNumber))
      transferLoader.reload()
      warehouseLoader.reload()
      return true
    } catch (error) {
      toast.error('Action failed', errMsg(error))
      return false
    } finally {
      setBusy(false)
    }
  }

  const dispatchTransfer = (transfer) => {
    return runTransferAction(() => TransfersApi.dispatch(transfer.id), transfer, 'Transfer dispatched')
  }
  const completeTransfer = (transfer) => {
    return runTransferAction(() => TransfersApi.complete(transfer.id), transfer, 'Transfer completed')
  }
  const cancelTransfer = async () => {
    const cancelled = await runTransferAction(
      () => TransfersApi.cancel(transferToCancel.id),
      transferToCancel,
      'Transfer cancelled',
    )
    if (cancelled) setTransferToCancel(null)
  }

  const openUtilization = openWarehouse ? utilizationById[openWarehouse.id] : null
  const canTransfer = canOperate && activeWarehouses.length > 1

  const renderWarehouseCard = (warehouse) => {
    const utilization = utilizationById[warehouse.id]
    const percent = utilizationPercent(utilization)
    const capacity = utilization?.capacity ?? warehouse.capacity
    const isInactive = warehouse.active === false
    return (
      <div key={warehouse.id} className={`wh-card ${isInactive ? 'inactive' : ''}`}>
        <div className="row" style={{ justifyContent: 'space-between', alignItems: 'flex-start' }}>
          <div style={{ minWidth: 0 }}>
            <div className="cell-strong" style={{ fontSize: 15 }}>{warehouse.name}</div>
            <div className="cell-sub mono">{warehouse.code}</div>
          </div>
          {isInactive
            ? <Badge tone="neutral" dot>Inactive</Badge>
            : <Badge tone="success" dot>Active</Badge>}
        </div>
        <div className="faint" style={{ fontSize: 12.5 }}>
          <div className="row" style={{ gap: 5 }}>
            <MapPin size={13} />
            {addressText(warehouse)}
          </div>
          <div className="row" style={{ gap: 5, marginTop: 3 }}>
            <User size={13} />
            {warehouse.managerUsername || 'No manager'}
          </div>
        </div>
        <div>
          <div className="row" style={{ justifyContent: 'space-between', fontSize: 12.5, marginBottom: 5 }}>
            <span className="faint">Utilization</span>
            <span className="mono">
              <strong>{pct(percent)}</strong>{' '}
              <span className="faint">· {num(utilization?.used)} / {num(capacity)}</span>
            </span>
          </div>
          <ProgressBar value={percent ?? 0} />
        </div>
        <div className="row" style={{ gap: 6 }}>
          <Button size="sm" icon={Boxes} onClick={() => openStock(warehouse)}>Stock</Button>
          <div className="spacer" />
          {canManageSites && (
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Edit"
              onClick={() => openEdit(warehouse)}
            >
              <Pencil size={15} />
            </Button>
          )}
          {canManageSites && warehouse.active !== false && (
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Deactivate"
              onClick={() => setWarehouseToDeactivate(warehouse)}
              style={{ color: 'var(--danger)' }}
            >
              <Ban size={15} />
            </Button>
          )}
        </div>
      </div>
    )
  }

  // Loading, error, empty list or the grid of warehouse cards.
  const renderWarehouses = () => {
    if (warehouseLoader.loading && (!warehouseLoader.data || warehouseLoader.error)) {
      return <Card><Loading label="Loading warehouses…" /></Card>
    }
    if (warehouseLoader.error) {
      return (
        <Card>
          <LoadError error={warehouseLoader.error} onRetry={warehouseLoader.reload} what="warehouses" />
        </Card>
      )
    }
    if (warehouses.length === 0) {
      return (
        <Card>
          <EmptyState
            icon={Building2}
            title="No warehouses"
            message={canManageSites ? 'Add your first warehouse.' : 'No warehouses have been set up yet.'}
            action={canManageSites && (
              <Button variant="primary" icon={Plus} onClick={openCreate}>Add warehouse</Button>
            )}
          />
        </Card>
      )
    }
    return (
      <div className="wh-grid">
        {warehouses.map(renderWarehouseCard)}
      </div>
    )
  }

  const renderTransferRow = (transfer) => {
    const from = warehouseLabel(transfer.sourceWarehouseId)
    const to = warehouseLabel(transfer.destinationWarehouseId)
    return (
      <tr key={transfer.id}>
        <td>
          <div className="cell-strong mono">{transfer.transferNumber || `#${transfer.id}`}</div>
          <div className="cell-sub">{transfer.requestedBy ? `by ${transfer.requestedBy}` : ''}</div>
        </td>
        <td>
          {transfer.productName || `#${transfer.productId}`}
          {transfer.notes && <div className="cell-sub">{transfer.notes}</div>}
        </td>
        <td>
          <span className="row mono" style={{ gap: 6, fontSize: 12.5 }}>
            {from} <MoveRight size={13} /> {to}
          </span>
        </td>
        <td className="num mono">{num(transfer.quantity)}</td>
        <td><StatusBadge status={transfer.status} /></td>
        <td className="faint" style={{ fontSize: 12 }}>
          <div>Requested {dtTime(transfer.createdAt)}</div>
          {transfer.dispatchedAt && <div>Dispatched {dtTime(transfer.dispatchedAt)}</div>}
          {transfer.completedAt && <div>Completed {dtTime(transfer.completedAt)}</div>}
        </td>
        <td>
          {canOperate && (
            <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
              {transfer.status === 'REQUESTED' && (
                <Button
                  variant="ghost"
                  size="sm"
                  className="btn-icon"
                  title="Dispatch"
                  disabled={busy}
                  onClick={() => dispatchTransfer(transfer)}
                >
                  <Send size={15} />
                </Button>
              )}
              {transfer.status === 'IN_TRANSIT' && (
                <Button
                  variant="ghost"
                  size="sm"
                  className="btn-icon"
                  title="Complete (receive at destination)"
                  disabled={busy}
                  onClick={() => completeTransfer(transfer)}
                  style={{ color: 'var(--success)' }}
                >
                  <CheckCircle2 size={15} />
                </Button>
              )}
              {(transfer.status === 'REQUESTED' || transfer.status === 'IN_TRANSIT') && (
                <Button
                  variant="ghost"
                  size="sm"
                  className="btn-icon"
                  title="Cancel"
                  disabled={busy}
                  onClick={() => setTransferToCancel(transfer)}
                  style={{ color: 'var(--danger)' }}
                >
                  <XCircle size={15} />
                </Button>
              )}
            </div>
          )}
        </td>
      </tr>
    )
  }

  // Loading, error, empty list or the table of transfers.
  const renderTransfers = () => {
    if (transferLoader.loading && (!transferLoader.data || transferLoader.error)) {
      return <Loading label="Loading transfers…" />
    }
    if (transferLoader.error) {
      return <LoadError error={transferLoader.error} onRetry={transferLoader.reload} what="transfers" />
    }
    if (!transferLoader.data?.length) {
      return (
        <EmptyState
          icon={ArrowLeftRight}
          title="No transfers"
          message={transferStatusFilter
            ? 'No transfers with this status.'
            : 'Move stock between warehouses with a transfer.'}
          action={canTransfer && (
            <Button variant="primary" icon={ArrowLeftRight} onClick={() => openTransfer()}>
              New transfer
            </Button>
          )}
        />
      )
    }
    return (
      <Table columns={TRANSFER_COLUMNS}>
        {transferLoader.data.map(renderTransferRow)}
      </Table>
    )
  }

  // Buttons at the bottom of the stock drawer.
  const renderDrawerFooter = () => (
    <>
      {activeWarehouses.length > 1 && (
        <Button icon={ArrowLeftRight} onClick={() => openTransfer(openWarehouse.id)}>Transfer out</Button>
      )}
      <div className="spacer" />
      <Button icon={SlidersHorizontal} onClick={() => openOperation('adjust')}>Adjust</Button>
      <Button icon={PackageMinus} onClick={() => openOperation('pick')}>Pick</Button>
      <Button variant="primary" icon={PackagePlus} onClick={() => openOperation('receive')}>Receive</Button>
    </>
  )

  // Loading, empty list or the stock table of the open warehouse.
  const renderStock = () => {
    if (warehouseStock == null) return <Loading label="Loading stock…" />
    if (warehouseStock.length === 0) {
      return (
        <EmptyState
          icon={Boxes}
          title="No stock here yet"
          message={canOperate ? 'Use Receive to book goods into this warehouse.' : ''}
        />
      )
    }

    const columns = [{ label: 'Product' }, { label: 'Bin' }, { label: 'Qty', num: true }]
    if (canOperate) columns.push({ label: '', width: 80 })

    return (
      <Table columns={columns}>
        {warehouseStock.map((row) => (
          <tr key={row.id ?? row.productId}>
            <td>
              <div className="cell-strong">{row.productName || `#${row.productId}`}</div>
              <div className="cell-sub">#{row.productId}</div>
            </td>
            <td className="mono">{row.binLocation || <span className="faint">—</span>}</td>
            <td className="num mono cell-strong">{num(row.quantity)}</td>
            {canOperate && (
              <td>
                <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
                  <Button
                    variant="ghost"
                    size="sm"
                    className="btn-icon"
                    title="Pick"
                    onClick={() => openOperation('pick', row)}
                    disabled={!row.quantity}
                  >
                    <PackageMinus size={15} />
                  </Button>
                  <Button
                    variant="ghost"
                    size="sm"
                    className="btn-icon"
                    title="Adjust"
                    onClick={() => openOperation('adjust', row)}
                  >
                    <SlidersHorizontal size={15} />
                  </Button>
                </div>
              </td>
            )}
          </tr>
        ))}
      </Table>
    )
  }

  // Product choices of the stock operation dialog:
  // "Receive" offers every product, "Pick" and "Adjust" only what this warehouse has in stock.
  const renderOperationProducts = () => {
    if (stockOperation.kind === 'receive') {
      return products.map((product) => (
        <option key={product.id} value={product.id}>{product.name} (#{product.id})</option>
      ))
    }
    return (warehouseStock || []).map((row) => (
      <option key={row.productId} value={row.productId}>
        {row.productName || `#${row.productId}`} — {num(row.quantity)} in stock
      </option>
    ))
  }

  // The form inside the stock operation dialog.
  const renderOperationForm = () => {
    const isAdjust = stockOperation.kind === 'adjust'
    return (
      <div className="form-grid">
        <Field label="Product" full>
          <Select
            value={stockOperation.productId}
            onChange={(event) => updateOperation({ productId: event.target.value })}
          >
            <option value="">Select product…</option>
            {renderOperationProducts()}
          </Select>
        </Field>
        <Field label={isAdjust ? 'Counted quantity' : 'Quantity'}>
          <Input
            type="number"
            min={isAdjust ? 0 : 1}
            step="1"
            value={stockOperation.quantity}
            onChange={(event) => updateOperation({ quantity: event.target.value })}
          />
        </Field>
        {stockOperation.kind === 'receive' && (
          <Field label="Bin location" hint="optional">
            <Input
              placeholder="A-01-03"
              value={stockOperation.binLocation}
              onChange={(event) => updateOperation({ binLocation: event.target.value })}
            />
          </Field>
        )}
        {isAdjust && (
          <Field label="Reason">
            <Input
              placeholder="Cycle count, damage…"
              value={stockOperation.reason}
              onChange={(event) => updateOperation({ reason: event.target.value })}
            />
          </Field>
        )}
      </div>
    )
  }

  // The form inside the create / edit warehouse dialog.
  const renderWarehouseForm = () => {
    const form = formModal.data
    return (
      <form onSubmit={saveForm}>
        <div className="form-grid">
          <Field label="Code" hint="unique, e.g. WH-NORTH">
            <Input
              autoFocus
              value={form.code}
              onChange={(event) => updateForm({ code: event.target.value })}
              required
            />
          </Field>
          <Field label="Name">
            <Input value={form.name} onChange={(event) => updateForm({ name: event.target.value })} required />
          </Field>
          <Field label="Address" full>
            <Textarea value={form.address} onChange={(event) => updateForm({ address: event.target.value })} />
          </Field>
          <Field label="City">
            <Input value={form.city} onChange={(event) => updateForm({ city: event.target.value })} />
          </Field>
          <Field label="Country">
            <Input value={form.country} onChange={(event) => updateForm({ country: event.target.value })} />
          </Field>
          <Field label="Capacity" hint="units">
            <Input
              type="number"
              min="1"
              step="1"
              value={form.capacity}
              onChange={(event) => updateForm({ capacity: event.target.value })}
              required
            />
          </Field>
          <Field label="Manager username">
            <Input
              placeholder="warehouse"
              value={form.managerUsername}
              onChange={(event) => updateForm({ managerUsername: event.target.value })}
            />
          </Field>
          {formModal.mode === 'edit' && (
            <Field label="Status">
              <label className="row" style={{ gap: 6, fontSize: 13, cursor: 'pointer', height: 38 }}>
                <input
                  type="checkbox"
                  checked={!!form.active}
                  onChange={(event) => updateForm({ active: event.target.checked })}
                /> Active
              </label>
            </Field>
          )}
        </div>
      </form>
    )
  }

  // The form inside the "New stock transfer" dialog.
  const renderTransferForm = () => {
    // The destination must be another warehouse; only products the source has in stock can be moved.
    const destinations = activeWarehouses.filter(
      (warehouse) => String(warehouse.id) !== transferForm.sourceWarehouseId,
    )
    const productsInStock = sourceStock.filter((row) => row.quantity > 0)
    const hasNoSourceStock = transferForm.sourceWarehouseId && sourceStock.length === 0
    return (
      <div className="form-grid">
        <Field label="From">
          <Select value={transferForm.sourceWarehouseId} onChange={(event) => pickSource(event.target.value)}>
            <option value="">Source warehouse…</option>
            {activeWarehouses.map((warehouse) => (
              <option key={warehouse.id} value={warehouse.id}>{warehouse.code} — {warehouse.name}</option>
            ))}
          </Select>
        </Field>
        <Field label="To">
          <Select
            value={transferForm.destinationWarehouseId}
            onChange={(event) => updateTransfer({ destinationWarehouseId: event.target.value })}
          >
            <option value="">Destination warehouse…</option>
            {destinations.map((warehouse) => (
              <option key={warehouse.id} value={warehouse.id}>{warehouse.code} — {warehouse.name}</option>
            ))}
          </Select>
        </Field>
        <Field label="Product" full hint={hasNoSourceStock ? '(no stock at source)' : ''}>
          <Select
            value={transferForm.productId}
            onChange={(event) => updateTransfer({ productId: event.target.value })}
            disabled={!transferForm.sourceWarehouseId}
          >
            <option value="">Select product…</option>
            {productsInStock.map((row) => (
              <option key={row.productId} value={row.productId}>
                {row.productName || `#${row.productId}`} — {num(row.quantity)} available
              </option>
            ))}
          </Select>
        </Field>
        <Field label="Quantity" hint={transferForm.productId ? `max ${availableAtSource}` : ''}>
          <Input
            type="number"
            min="1"
            max={availableAtSource || undefined}
            step="1"
            value={transferForm.quantity}
            onChange={(event) => updateTransfer({ quantity: event.target.value })}
          />
        </Field>
        <Field label="Notes">
          <Input
            value={transferForm.notes}
            onChange={(event) => updateTransfer({ notes: event.target.value })}
          />
        </Field>
      </div>
    )
  }

  let drawerSubtitle = ''
  if (openWarehouse) {
    const place = [openWarehouse.city, openWarehouse.country].filter(Boolean).join(', ')
    drawerSubtitle = `${openWarehouse.code} · ${place}`
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Warehouses</h2>
          <p>
            {num(warehouses.length)} {showInactive ? '' : 'active '}warehouses
            {!canOperate && ' · read-only'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={refresh}>Refresh</Button>
          {canTransfer && <Button icon={ArrowLeftRight} onClick={() => openTransfer()}>New transfer</Button>}
          {canManageSites && <Button variant="primary" icon={Plus} onClick={openCreate}>Add warehouse</Button>}
        </div>
      </div>

      <div className="tabs" style={{ maxWidth: 340, marginBottom: 18 }}>
        <button
          className={activeTab === 'warehouses' ? 'active' : ''}
          onClick={() => setActiveTab('warehouses')}
        >
          Warehouses
        </button>
        <button
          className={activeTab === 'transfers' ? 'active' : ''}
          onClick={() => setActiveTab('transfers')}
        >
          Transfers
        </button>
      </div>

      {activeTab === 'warehouses' && (
        <>
          <div className="toolbar">
            <label className="row" style={{ gap: 6, fontSize: 13, cursor: 'pointer' }}>
              <input
                type="checkbox"
                checked={showInactive}
                onChange={(event) => setShowInactive(event.target.checked)}
              /> Show inactive warehouses
            </label>
          </div>
          {renderWarehouses()}
        </>
      )}

      {activeTab === 'transfers' && (
        <>
          <div className="toolbar">
            <Select
              value={transferStatusFilter}
              onChange={(event) => setTransferStatusFilter(event.target.value)}
              style={{ maxWidth: 200 }}
            >
              <option value="">All statuses</option>
              {TRANSFER_STATUSES.map((status) => (
                <option key={status} value={status}>{humanize(status)}</option>
              ))}
            </Select>
          </div>
          <Card noBody>
            {renderTransfers()}
          </Card>
        </>
      )}

      {/* Stock drawer */}
      <Drawer
        open={!!openWarehouse}
        onClose={closeDrawer}
        title={openWarehouse ? `${openWarehouse.name}` : ''}
        subtitle={drawerSubtitle}
        footer={openWarehouse && canOperate && openWarehouse.active !== false && renderDrawerFooter()}
      >
        {openWarehouse && (
          <>
            <div className="kpi-inline">
              <KV label="Capacity">{num(openUtilization?.capacity ?? openWarehouse.capacity)}</KV>
              <KV label="Used">{num(openUtilization?.used)}</KV>
              <KV label="Available">{num(openUtilization?.available)}</KV>
              <KV label="Utilization">{pct(utilizationPercent(openUtilization), 1)}</KV>
            </div>
            <ProgressBar value={utilizationPercent(openUtilization) ?? 0} />
            <div>
              <SectionLabel>Stock in this warehouse</SectionLabel>
              <Card noBody>
                {renderStock()}
              </Card>
            </div>
            <div className="faint" style={{ fontSize: 12 }}>
              Created {dt(openWarehouse.createdAt)} · Manager: {openWarehouse.managerUsername || '—'}
            </div>
          </>
        )}
      </Drawer>

      {/* Stock operation */}
      <Modal
        open={!!stockOperation}
        onClose={() => setStockOperation(null)}
        title={stockOperation
          ? `${STOCK_OPERATIONS[stockOperation.kind].title} · ${openWarehouse?.code || ''}`
          : ''}
        footer={stockOperation && (
          <>
            <Button onClick={() => setStockOperation(null)} disabled={busy}>Cancel</Button>
            <Button
              variant="primary"
              icon={STOCK_OPERATIONS[stockOperation.kind].icon}
              onClick={saveOperation}
              disabled={busy}
            >
              {busy ? 'Saving…' : STOCK_OPERATIONS[stockOperation.kind].title}
            </Button>
          </>
        )}
      >
        {stockOperation && renderOperationForm()}
      </Modal>

      {/* Create / edit warehouse */}
      <Modal
        open={!!formModal}
        onClose={() => setFormModal(null)}
        size="lg"
        title={formModal?.mode === 'create' ? 'Add warehouse' : `Edit ${formModal?.data.code}`}
        footer={(
          <>
            <Button onClick={() => setFormModal(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" onClick={saveForm} disabled={busy}>
              {busy ? 'Saving…' : 'Save warehouse'}
            </Button>
          </>
        )}
      >
        {formModal && renderWarehouseForm()}
      </Modal>

      {/* New transfer */}
      <Modal
        open={!!transferForm}
        onClose={() => setTransferForm(null)}
        title="New stock transfer"
        footer={(
          <>
            <Button onClick={() => setTransferForm(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" icon={ArrowLeftRight} onClick={saveTransfer} disabled={busy}>
              {busy ? 'Saving…' : 'Request transfer'}
            </Button>
          </>
        )}
      >
        {transferForm && renderTransferForm()}
      </Modal>

      <ConfirmDialog
        open={!!warehouseToDeactivate}
        onClose={() => setWarehouseToDeactivate(null)}
        onConfirm={deactivateWarehouse}
        busy={busy}
        confirmText="Deactivate"
        title="Deactivate warehouse"
        message={
          `Deactivate ${warehouseToDeactivate?.code} (${warehouseToDeactivate?.name})? `
          + 'Warehouses that still hold stock cannot be deactivated.'
        }
      />
      <ConfirmDialog
        open={!!transferToCancel}
        onClose={() => setTransferToCancel(null)}
        busy={busy}
        confirmText="Cancel transfer"
        onConfirm={cancelTransfer}
        title="Cancel transfer"
        message={
          `Cancel transfer ${transferToCancel?.transferNumber || ''}? `
          + 'Reserved stock returns to the source warehouse.'
        }
      />
    </>
  )
}
