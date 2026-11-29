import { useEffect, useMemo, useState } from 'react'
import {
  Search, Warehouse, Settings2, TrendingUp, TrendingDown, AlertTriangle, History, Plus, RefreshCw, Undo2,
  SlidersHorizontal,
} from 'lucide-react'
import { Inventory as InventoryApi, Products as ProductsApi, errMsg, msgOf } from '../api/client.js'
import { useClampPage } from '../hooks.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import {
  Button, Card, Table, Modal, Drawer, Field, Input, Select, Pager, KV, SectionLabel,
  Loading, EmptyState, LoadError, Badge, StatusBadge, num, dtTime,
} from '../components/ui.jsx'

// The stock movements offered in the "Manage stock" dialog.
const STOCK_OPERATIONS = {
  restock: { label: 'Restock (+)', icon: TrendingUp, successTitle: 'Stock restocked' },
  reduce: { label: 'Reduce (−)', icon: TrendingDown, successTitle: 'Stock reduced' },
  release: { label: 'Release / return (+)', icon: Undo2, successTitle: 'Stock released' },
  adjust: { label: 'Set exact stock', icon: SlidersHorizontal, successTitle: 'Stock adjusted' },
}
const NEW_OPERATION = { mode: 'restock', qty: '', notes: '' }

const TABLE_COLUMNS = [
  { label: 'Product' },
  { label: 'Stock level' },
  { label: 'Reorder', num: true },
  { label: 'Daily use', num: true },
  { label: 'Location' },
  { label: 'Status' },
  { label: 'Last restocked' },
  { label: '', width: 90 },
]
const TRANSACTION_COLUMNS = [
  { label: 'When' },
  { label: 'Type' },
  { label: 'Change', num: true },
  { label: 'Stock', num: true },
  { label: 'By / notes' },
]

// Transaction types that take stock out.
const STOCK_OUT_TYPES = /SALE|REDUC|OUT|PICK/i

// The backend sends `lowStock`; when it is missing, compare the stock with the reorder level.
function isLowStock(item) {
  if (typeof item.lowStock === 'boolean') return item.lowStock
  return (item.currentStock ?? 0) <= (item.reorderLevel ?? 0)
}

// Name of an inventory row for dialog titles.
function itemName(item) {
  return item.productName || '#' + item.productId
}

// True when the search text is empty or found in the product name, product id or location.
function matchesSearch(item, searchText) {
  if (!searchText) return true
  const text = `${item.productName} ${item.productId} ${item.location || ''}`
  return text.toLowerCase().includes(searchText.toLowerCase())
}

// Signed change of a stock transaction, whichever fields the backend filled in.
function transactionChange(transaction) {
  if (transaction.change != null) return Number(transaction.change)
  if (transaction.previousStock != null && transaction.newStock != null) {
    return Number(transaction.newStock) - Number(transaction.previousStock)
  }
  const quantity = Number(transaction.quantity ?? 0)
  const type = transaction.transactionType || transaction.type || ''
  if (STOCK_OUT_TYPES.test(type)) return -Math.abs(quantity)
  return quantity
}

// What is wrong with the entered stock movement, as { title, detail }; null when it is valid.
function findOperationProblem(operation, item) {
  const quantity = Number(operation.qty)
  if (operation.mode === 'adjust') {
    if (operation.qty === '' || !Number.isInteger(quantity) || quantity < 0) {
      return { title: 'Enter the new stock level (0 or more)' }
    }
    if (!operation.notes.trim()) return { title: 'A reason is required for adjustments' }
    return null
  }
  if (!Number.isInteger(quantity) || quantity <= 0) return { title: 'Enter a whole quantity greater than 0' }
  if (operation.mode === 'reduce' && quantity > (item.currentStock ?? 0)) {
    return { title: 'Insufficient stock', detail: `Only ${item.currentStock} in stock` }
  }
  return null
}

// What is wrong with the "Add inventory record" form, as { title }; null when it is valid.
function findNewRecordProblem(form) {
  if (!form.productId) return { title: 'Choose a product' }
  const reorderLevel = Number(form.reorderLevel)
  const maxCapacity = Number(form.maxCapacity)
  if (form.reorderLevel === '' || !Number.isInteger(reorderLevel) || reorderLevel < 0) {
    return { title: 'Reorder level must be a whole number, 0 or more' }
  }
  if (!Number.isInteger(maxCapacity) || maxCapacity <= 0) {
    return { title: 'Max capacity must be a whole number greater than 0' }
  }
  return null
}

// POST body for a new inventory record.
function buildNewRecordBody(form) {
  return {
    productId: Number(form.productId),
    reorderLevel: Number(form.reorderLevel),
    maxCapacity: Number(form.maxCapacity),
    location: form.location.trim() || null,
  }
}

// Badge in the Status column of the table.
function renderStockStatus(item) {
  if ((item.currentStock ?? 0) === 0) return <Badge tone="danger" dot>Out of stock</Badge>
  if (isLowStock(item)) return <Badge tone="warning" dot>Low stock</Badge>
  return <Badge tone="success" dot>In stock</Badge>
}

// Stock level as "current / max" with a coloured bar.
function StockBar({ current, max, low }) {
  const percent = max ? Math.min(100, Math.round((current / max) * 100)) : 0
  let color = 'var(--success)'
  if (low) {
    color = 'var(--danger)'
  } else if (percent < 40) {
    color = 'var(--warning)'
  }
  return (
    <div style={{ minWidth: 130 }}>
      <div className="row" style={{ justifyContent: 'space-between', marginBottom: 4 }}>
        <span className="mono cell-strong">{num(current)}</span>
        <span className="faint mono" style={{ fontSize: 11.5 }}>/ {num(max)}</span>
      </div>
      <div className="progress">
        <span style={{ width: `${percent}%`, background: color }} />
      </div>
    </div>
  )
}

export default function Inventory() {
  const toast = useToast()
  const { can } = useAuth()
  const canWrite = can(AUTHZ.INVENTORY_WRITE)

  const [inventoryItems, setInventoryItems] = useState([])
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState(null)
  const [searchText, setSearchText] = useState('')
  const [showOnlyLow, setShowOnlyLow] = useState(false)
  // Inventory row open in the "Manage stock" dialog (null when closed).
  const [managedItem, setManagedItem] = useState(null)
  const [operation, setOperation] = useState({ ...NEW_OPERATION })
  const [reorderInput, setReorderInput] = useState('')
  const [consumptionInput, setConsumptionInput] = useState('')
  // What is being saved right now: '', 'op', 'reorder', 'consumption' or 'create'.
  const [busyAction, setBusyAction] = useState('')
  // Inventory row whose history drawer is open (null when closed).
  const [historyItem, setHistoryItem] = useState(null)
  const [transactionPage, setTransactionPage] = useState(null)
  const [transactionPageIndex, setTransactionPageIndex] = useState(0)
  const [salesRate, setSalesRate] = useState(null)
  // Form of the "Add inventory record" dialog (null when closed).
  const [newRecord, setNewRecord] = useState(null)
  const [products, setProducts] = useState([])

  const load = async () => {
    setLoading(true)
    setLoadError(null)
    try {
      setInventoryItems(await InventoryApi.list())
    } catch (error) {
      setLoadError(error)
      toast.error('Failed to load inventory', errMsg(error))
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    load()
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  const filteredItems = useMemo(() => {
    return inventoryItems.filter((item) => {
      return matchesSearch(item, searchText) && (!showOnlyLow || isLowStock(item))
    })
  }, [inventoryItems, searchText, showOnlyLow])

  const lowStockCount = useMemo(() => inventoryItems.filter(isLowStock).length, [inventoryItems])

  // Put a fresh copy of one row into the list and into the open "Manage stock" dialog.
  const replaceRow = (freshItem) => {
    if (!freshItem?.productId) return
    const isSameProduct = (item) => item.productId === freshItem.productId
    setInventoryItems((list) => list.map((item) => (isSameProduct(item) ? freshItem : item)))
    setManagedItem((current) => (current && isSameProduct(current) ? freshItem : current))
  }

  // Reload one row; if that fails, reload the whole list.
  const refreshRow = async (productId) => {
    try {
      replaceRow(await InventoryApi.get(productId))
    } catch {
      load()
    }
  }

  // ---- manage stock ----
  const openManage = (item) => {
    setManagedItem(item)
    setOperation({ ...NEW_OPERATION })
    setReorderInput(item.reorderLevel ?? '')
    setConsumptionInput(item.averageDailyConsumption ?? '')
  }

  const updateOperation = (changes) => setOperation({ ...operation, ...changes })

  const applyOperation = async () => {
    const problem = findOperationProblem(operation, managedItem)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const productId = managedItem.productId
    const quantity = Number(operation.qty)
    const notes = operation.notes.trim()

    setBusyAction('op')
    try {
      let response
      if (operation.mode === 'adjust') {
        response = await InventoryApi.adjust(productId, { newStock: quantity, reason: notes })
      } else {
        // performedBy comes from the JWT on the server; the body is { quantity, notes? }.
        const body = { quantity }
        if (notes) body.notes = notes
        response = await InventoryApi[operation.mode](productId, body)
      }
      toast.success(STOCK_OPERATIONS[operation.mode].successTitle, msgOf(response))
      if (response?.inventory) {
        replaceRow(response.inventory)
      } else {
        await refreshRow(productId)
      }
      setOperation((current) => ({ ...current, qty: '', notes: '' }))
    } catch (error) {
      toast.error('Stock update failed', errMsg(error))
    } finally {
      setBusyAction('')
    }
  }

  // Saves the reorder level (kind 'reorder') or the average daily use (kind 'consumption').
  const saveSetting = async (kind) => {
    const isReorder = kind === 'reorder'
    const rawValue = isReorder ? reorderInput : consumptionInput
    const value = Number(rawValue)
    if (rawValue === '' || isNaN(value) || value < 0) {
      toast.error('Enter a value of 0 or more')
      return
    }
    if (isReorder && !Number.isInteger(value)) {
      toast.error('Reorder level must be a whole number')
      return
    }

    setBusyAction(kind)
    try {
      let response
      if (isReorder) {
        response = await InventoryApi.setReorder(managedItem.productId, value)
      } else {
        response = await InventoryApi.setConsumption(managedItem.productId, value)
      }
      toast.success(isReorder ? 'Reorder level updated' : 'Consumption updated', msgOf(response))
      if (response?.inventory) {
        replaceRow(response.inventory)
      } else {
        await refreshRow(managedItem.productId)
      }
    } catch (error) {
      toast.error('Update failed', errMsg(error))
    } finally {
      setBusyAction('')
    }
  }

  // ---- history drawer ----
  useClampPage(transactionPage, transactionPageIndex, setTransactionPageIndex)

  const openHistory = (item) => {
    setHistoryItem(item)
    setTransactionPageIndex(0)
    setTransactionPage(null)
    setSalesRate(null)
  }

  // Load one page of transactions when the drawer opens or the page changes.
  useEffect(() => {
    if (!historyItem) return undefined
    // The cleanup sets this to false, so a late answer for a closed drawer or an old page is ignored.
    let active = true
    setTransactionPage(null)
    InventoryApi.transactions(historyItem.productId, transactionPageIndex, 12)
      .then((page) => {
        if (active) setTransactionPage(page)
      })
      .catch((error) => {
        if (!active) return
        setTransactionPage({ items: [], totalPages: 0, totalElements: 0 })
        toast.error('Could not load history', errMsg(error))
      })
    return () => {
      active = false
    }
  }, [historyItem, transactionPageIndex, toast])

  // Sales of the last 30 days for the top of the drawer.
  useEffect(() => {
    if (!historyItem) return
    InventoryApi.salesRate(historyItem.productId, 30)
      .then(setSalesRate)
      .catch(() => setSalesRate(null))
  }, [historyItem])

  // ---- create record ----
  const openCreate = async () => {
    setNewRecord({ productId: '', reorderLevel: '10', maxCapacity: '500', location: '' })
    try {
      const page = await ProductsApi.list(0, 500)
      setProducts(page.items)
    } catch {
      setProducts([])
    }
  }

  // Products that do not have an inventory record yet.
  const untrackedProducts = useMemo(() => {
    const trackedIds = new Set(inventoryItems.map((item) => String(item.productId)))
    return products.filter((product) => !trackedIds.has(String(product.id)))
  }, [products, inventoryItems])

  const updateNewRecord = (changes) => setNewRecord({ ...newRecord, ...changes })

  const saveNewRecord = async () => {
    const problem = findNewRecordProblem(newRecord)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    setBusyAction('create')
    try {
      const response = await InventoryApi.create(buildNewRecordBody(newRecord))
      toast.success('Inventory record created', msgOf(response))
      setNewRecord(null)
      load()
    } catch (error) {
      toast.error('Create failed', errMsg(error))
    } finally {
      setBusyAction('')
    }
  }

  const renderItemRow = (item) => (
    <tr key={item.productId}>
      <td>
        <div className="cell-strong">{item.productName || `Product #${item.productId}`}</div>
        <div className="cell-sub">#{item.productId}</div>
      </td>
      <td><StockBar current={item.currentStock} max={item.maxCapacity} low={isLowStock(item)} /></td>
      <td className="num mono">{num(item.reorderLevel)}</td>
      <td className="num mono">{num(item.averageDailyConsumption)}</td>
      <td>{item.location || <span className="faint">—</span>}</td>
      <td>{renderStockStatus(item)}</td>
      <td className="faint" style={{ fontSize: 12.5 }}>{dtTime(item.lastRestocked)}</td>
      <td>
        <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
          <Button
            variant="ghost"
            size="sm"
            className="btn-icon"
            title="Transaction history"
            onClick={() => openHistory(item)}
          >
            <History size={16} />
          </Button>
          {canWrite && (
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Manage stock"
              onClick={() => openManage(item)}
            >
              <Settings2 size={16} />
            </Button>
          )}
        </div>
      </td>
    </tr>
  )

  // Loading, error, empty list or the table itself.
  const renderTable = () => {
    if (loading) return <Loading label="Loading inventory…" />
    if (loadError) return <LoadError error={loadError} onRetry={load} what="inventory" />
    if (filteredItems.length === 0) {
      return (
        <EmptyState
          icon={Warehouse}
          title="No inventory records"
          message={showOnlyLow
            ? 'No items are at or below their reorder level.'
            : 'Inventory is created automatically when you add products.'}
        />
      )
    }
    return (
      <Table columns={TABLE_COLUMNS}>
        {filteredItems.map(renderItemRow)}
      </Table>
    )
  }

  const renderTransactionRow = (transaction, index) => {
    const change = transactionChange(transaction)
    const note = transaction.notes || transaction.reason
    return (
      <tr key={transaction.id ?? index}>
        <td className="faint" style={{ fontSize: 12.5, whiteSpace: 'nowrap' }}>
          {dtTime(transaction.timestamp || transaction.transactionDate || transaction.createdAt)}
        </td>
        <td><StatusBadge status={transaction.transactionType || transaction.type} /></td>
        <td
          className="num mono cell-strong"
          style={{ color: change < 0 ? 'var(--danger)' : 'var(--success)' }}
        >
          {change > 0 ? '+' : ''}{num(change)}
        </td>
        <td className="num mono">
          {transaction.previousStock != null ? `${num(transaction.previousStock)} → ` : ''}
          {num(transaction.newStock ?? transaction.stockAfter)}
        </td>
        <td style={{ fontSize: 12.5 }}>
          {transaction.performedBy || '—'}
          {note && <div className="cell-sub">{note}</div>}
        </td>
      </tr>
    )
  }

  // Loading, empty list or the transactions table of the history drawer.
  const renderTransactions = () => {
    if (!transactionPage) return <Loading label="Loading history…" />
    if (transactionPage.items.length === 0) return <EmptyState icon={History} title="No transactions yet" />
    return (
      <>
        <Table columns={TRANSACTION_COLUMNS}>
          {transactionPage.items.map(renderTransactionRow)}
        </Table>
        <Pager
          page={transactionPageIndex}
          totalPages={transactionPage.totalPages}
          totalElements={transactionPage.totalElements}
          onPage={setTransactionPageIndex}
        />
      </>
    )
  }

  const OperationIcon = STOCK_OPERATIONS[operation.mode].icon
  const isAdjust = operation.mode === 'adjust'
  const isCreating = busyAction === 'create'

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Inventory</h2>
          <p>
            {num(inventoryItems.length)} tracked items · {lowStockCount} low on stock
            {!canWrite && ' · read-only'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={load} disabled={loading}>Refresh</Button>
          {canWrite && <Button variant="primary" icon={Plus} onClick={openCreate}>Add record</Button>}
        </div>
      </div>

      <div className="toolbar">
        <div className="search">
          <Search size={16} />
          <input
            placeholder="Search by product or location…"
            value={searchText}
            onChange={(event) => setSearchText(event.target.value)}
          />
        </div>
        <Button
          variant={showOnlyLow ? 'primary' : 'default'}
          icon={AlertTriangle}
          onClick={() => setShowOnlyLow((value) => !value)}
        >
          Low stock {lowStockCount ? `(${lowStockCount})` : ''}
        </Button>
      </div>

      <Card noBody>
        {renderTable()}
      </Card>

      {/* Manage stock */}
      <Modal
        open={!!managedItem}
        onClose={() => setManagedItem(null)}
        title={managedItem ? `Manage · ${itemName(managedItem)}` : ''}
      >
        {managedItem && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 20 }}>
            <div className="kpi-inline">
              <KV label="Current stock">
                <span style={{ fontSize: 20, fontWeight: 700 }}>{num(managedItem.currentStock)}</span>
              </KV>
              <KV label="Reorder level">
                <span style={{ fontSize: 20, fontWeight: 700 }}>{num(managedItem.reorderLevel)}</span>
              </KV>
              <KV label="Max capacity">
                <span style={{ fontSize: 20, fontWeight: 700 }}>{num(managedItem.maxCapacity)}</span>
              </KV>
              <KV label="Status">
                {isLowStock(managedItem)
                  ? <Badge tone="warning" dot>Low stock</Badge>
                  : <Badge tone="success" dot>OK</Badge>}
              </KV>
            </div>

            <div>
              <div className="field"><label>Stock movement</label></div>
              <div className="row" style={{ gap: 8, flexWrap: 'wrap' }}>
                <Select
                  value={operation.mode}
                  onChange={(event) => setOperation({ mode: event.target.value, qty: '', notes: '' })}
                  style={{ maxWidth: 190 }}
                >
                  {Object.entries(STOCK_OPERATIONS).map(([mode, config]) => (
                    <option key={mode} value={mode}>{config.label}</option>
                  ))}
                </Select>
                <Input
                  type="number"
                  min={isAdjust ? 0 : 1}
                  placeholder={isAdjust ? 'New stock' : 'Quantity'}
                  value={operation.qty}
                  onChange={(event) => updateOperation({ qty: event.target.value })}
                  style={{ flex: 1, minWidth: 100 }}
                />
              </div>
              <div className="row" style={{ gap: 8, marginTop: 8 }}>
                <Input
                  placeholder={isAdjust ? 'Reason (required)' : 'Notes (optional)'}
                  value={operation.notes}
                  onChange={(event) => updateOperation({ notes: event.target.value })}
                />
                <Button
                  variant="primary"
                  icon={OperationIcon}
                  onClick={applyOperation}
                  disabled={busyAction === 'op'}
                >
                  {busyAction === 'op' ? 'Saving…' : 'Apply'}
                </Button>
              </div>
              <div className="faint" style={{ fontSize: 12, marginTop: 6 }}>
                {operation.mode === 'restock' && 'Adds stock; rejected if it would exceed max capacity.'}
                {operation.mode === 'reduce' && 'Removes stock; rejected if there is not enough.'}
                {operation.mode === 'release' && 'Returns stock from a cancelled order (no capacity check).'}
                {operation.mode === 'adjust' && 'Sets the stock to an exact count after a stock-take.'}
              </div>
            </div>

            <div className="two-col">
              <div>
                <div className="field"><label>Reorder level</label></div>
                <div className="row" style={{ gap: 8 }}>
                  <Input
                    type="number"
                    min="0"
                    value={reorderInput}
                    onChange={(event) => setReorderInput(event.target.value)}
                  />
                  <Button onClick={() => saveSetting('reorder')} disabled={busyAction === 'reorder'}>
                    Save
                  </Button>
                </div>
              </div>
              <div>
                <div className="field"><label>Avg daily use</label></div>
                <div className="row" style={{ gap: 8 }}>
                  <Input
                    type="number"
                    min="0"
                    step="0.1"
                    value={consumptionInput}
                    onChange={(event) => setConsumptionInput(event.target.value)}
                  />
                  <Button onClick={() => saveSetting('consumption')} disabled={busyAction === 'consumption'}>
                    Save
                  </Button>
                </div>
              </div>
            </div>
          </div>
        )}
      </Modal>

      {/* Transaction history */}
      <Drawer
        open={!!historyItem}
        onClose={() => setHistoryItem(null)}
        title={historyItem ? `History · ${itemName(historyItem)}` : ''}
        subtitle={historyItem
          ? `Current stock ${num(historyItem.currentStock)} · reorder at ${num(historyItem.reorderLevel)}`
          : ''}
      >
        {historyItem && (
          <>
            <div className="kpi-inline">
              <KV label="Sold (30 days)">{num(salesRate?.totalSold)}</KV>
              <KV label="Daily sales rate">
                {salesRate?.dailySalesRate != null ? Number(salesRate.dailySalesRate).toFixed(2) : '—'}
              </KV>
              <KV label="Location">{historyItem.location || '—'}</KV>
              <KV label="Last restocked">{dtTime(historyItem.lastRestocked)}</KV>
            </div>
            <div>
              <SectionLabel>Stock transactions</SectionLabel>
              <Card noBody>
                {renderTransactions()}
              </Card>
            </div>
          </>
        )}
      </Drawer>

      {/* Create inventory record */}
      <Modal
        open={!!newRecord}
        onClose={() => setNewRecord(null)}
        title="Add inventory record"
        footer={(
          <>
            <Button onClick={() => setNewRecord(null)} disabled={isCreating}>Cancel</Button>
            <Button variant="primary" onClick={saveNewRecord} disabled={isCreating}>
              {isCreating ? 'Saving…' : 'Create record'}
            </Button>
          </>
        )}
      >
        {newRecord && (
          <div className="form-grid">
            <Field
              label="Product"
              full
              hint={untrackedProducts.length ? '' : '(all products are already tracked)'}
            >
              <Select
                value={newRecord.productId}
                onChange={(event) => updateNewRecord({ productId: event.target.value })}
              >
                <option value="">Select product…</option>
                {untrackedProducts.map((product) => (
                  <option key={product.id} value={product.id}>{product.name} (#{product.id})</option>
                ))}
              </Select>
            </Field>
            <Field label="Reorder level">
              <Input
                type="number"
                min="0"
                value={newRecord.reorderLevel}
                onChange={(event) => updateNewRecord({ reorderLevel: event.target.value })}
              />
            </Field>
            <Field label="Max capacity">
              <Input
                type="number"
                min="1"
                value={newRecord.maxCapacity}
                onChange={(event) => updateNewRecord({ maxCapacity: event.target.value })}
              />
            </Field>
            <Field label="Location" full>
              <Input
                placeholder="Aisle 3 / Bin B2"
                value={newRecord.location}
                onChange={(event) => updateNewRecord({ location: event.target.value })}
              />
            </Field>
            <p className="faint" style={{ fontSize: 12, margin: 0, gridColumn: '1 / -1' }}>
              The record starts with 0 units — use Restock afterwards.
            </p>
          </div>
        )}
      </Modal>
    </>
  )
}
