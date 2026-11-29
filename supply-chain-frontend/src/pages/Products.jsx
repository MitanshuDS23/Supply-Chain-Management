import { useEffect, useMemo, useState } from 'react'
import { Plus, Search, Pencil, Trash2, Package, RefreshCw } from 'lucide-react'
import {
  Products as ProductsApi, Suppliers as SuppliersApi, Inventory as InventoryApi,
  errMsg, msgOf, fieldErrorsOf,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { ACCESS, AUTHZ } from '../auth/roles.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea, Select,
  Loading, EmptyState, LoadError, Badge, money, num,
} from '../components/ui.jsx'

const EMPTY_FORM = {
  name: '',
  category: '',
  description: '',
  price: '',
  barcode: '',
  supplierId: '',
  quantity: '',
  reorderLevel: '',
  maxCapacity: '',
}

// Optional text fields of a product.
const TEXT_FIELDS = ['category', 'description', 'barcode', 'supplierId']

// Any value as trimmed text (null and undefined become '').
function toText(value) {
  if (value == null) return ''
  return String(value).trim()
}

// A price rounded to 2 decimals.
function roundPrice(value) {
  return Math.round(Number(value) * 100) / 100
}

// True when the search text is empty or found in the product's name, barcode, supplier name or id.
function matchesSearch(product, searchText) {
  if (!searchText) return true
  const text = `${product.name} ${product.barcode || ''} ${product.supplierName || ''} ${product.id}`
  return text.toLowerCase().includes(searchText.toLowerCase())
}

// Checks the form. Returns { field: message }; an empty object means the form is valid.
function validateProduct(form, mode) {
  const errors = {}
  if (!form.name?.trim()) errors.name = 'Name is required'
  // Price is required and must be > 0 (never default an empty field to 0).
  if (form.price === '' || !(Number(form.price) > 0)) errors.price = 'Price must be greater than 0'

  // The stock fields are only on the create form.
  if (mode !== 'create') return errors

  const quantity = form.quantity === '' ? 0 : Number(form.quantity)
  if (!Number.isInteger(quantity) || quantity < 0) errors.quantity = 'Whole number, 0 or more'

  if (form.reorderLevel !== '') {
    const reorderLevel = Number(form.reorderLevel)
    if (!(Number.isInteger(reorderLevel) && reorderLevel >= 0)) {
      errors.reorderLevel = 'Whole number, 0 or more'
    }
  }

  if (form.maxCapacity !== '') {
    const maxCapacity = Number(form.maxCapacity)
    if (!(Number.isInteger(maxCapacity) && maxCapacity > 0)) {
      errors.maxCapacity = 'Whole number greater than 0'
    } else if (quantity > maxCapacity) {
      errors.quantity = 'Exceeds max capacity'
    }
  }
  return errors
}

// POST body: required fields plus only the optional ones the user filled in.
function buildCreateBody(form) {
  const body = {
    name: form.name.trim(),
    price: roundPrice(form.price),
    quantity: form.quantity === '' ? 0 : Number(form.quantity),
  }
  for (const field of TEXT_FIELDS) {
    const text = toText(form[field])
    if (text) body[field] = text
  }
  if (form.reorderLevel !== '') body.reorderLevel = Number(form.reorderLevel)
  if (form.maxCapacity !== '') body.maxCapacity = Number(form.maxCapacity)
  return body
}

// PUT body: only the fields that changed ('' clears an optional text field).
function buildUpdateBody(form, original) {
  const body = {}
  if (form.name.trim() !== toText(original.name)) body.name = form.name.trim()
  if (roundPrice(form.price) !== roundPrice(original.price)) body.price = roundPrice(form.price)
  for (const field of TEXT_FIELDS) {
    const text = toText(form[field])
    if (text !== toText(original[field])) body[field] = text
  }
  return body
}

export default function Products() {
  const toast = useToast()
  const { can } = useAuth()
  const canWrite = can(AUTHZ.CATALOG_WRITE)
  const canSeeSuppliers = can(ACCESS.suppliers)
  const canSeeStock = can(ACCESS.inventory)

  const [products, setProducts] = useState([])
  // productId -> live current stock (the inventory service owns stock); null until it is loaded.
  const [stockByProductId, setStockByProductId] = useState(null)
  const [totalProducts, setTotalProducts] = useState(0)
  const [suppliers, setSuppliers] = useState([])
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState(null)
  const [searchText, setSearchText] = useState('')
  const [categoryFilter, setCategoryFilter] = useState('')
  // Add / edit dialog: null when closed, otherwise { mode: 'create' | 'edit', original, data }.
  const [modal, setModal] = useState(null)
  const [errors, setErrors] = useState({})
  const [saving, setSaving] = useState(false)
  const [productToDelete, setProductToDelete] = useState(null)
  const [deleting, setDeleting] = useState(false)

  // Live stock is loaded in the background; the product list does not wait for it.
  const loadStock = () => {
    InventoryApi.list()
      .then((inventory) => {
        const stockMap = {}
        for (const record of inventory) {
          stockMap[record.productId] = record.currentStock
        }
        setStockByProductId(stockMap)
      })
      .catch(() => setStockByProductId(null))
  }

  const load = async () => {
    setLoading(true)
    setLoadError(null)
    try {
      const page = await ProductsApi.list(0, 500)
      setProducts(page.items)
      setTotalProducts(page.totalElements)
      if (canSeeStock) loadStock()
    } catch (error) {
      setLoadError(error)
      toast.error('Failed to load products', errMsg(error))
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    load()
    if (canSeeSuppliers) {
      SuppliersApi.list()
        .then(setSuppliers)
        .catch(() => setSuppliers([]))
    }
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  // Categories of the loaded products, without duplicates, sorted.
  const categories = useMemo(() => {
    const names = products.map((product) => product.category).filter(Boolean)
    return [...new Set(names)].sort()
  }, [products])

  const filteredProducts = useMemo(() => {
    return products.filter((product) => {
      const matchesCategory = !categoryFilter || product.category === categoryFilter
      return matchesSearch(product, searchText) && matchesCategory
    })
  }, [products, searchText, categoryFilter])

  // Product.quantity is only the initial stock; show live stock from inventory-service instead.
  const showStockColumn = stockByProductId != null

  const openCreate = () => {
    setErrors({})
    setModal({ mode: 'create', data: { ...EMPTY_FORM } })
  }

  const openEdit = (product) => {
    setErrors({})
    setModal({
      mode: 'edit',
      original: product,
      // Empty values become '' so the inputs always have a value.
      data: {
        ...EMPTY_FORM,
        ...product,
        price: product.price ?? '',
        supplierId: product.supplierId || '',
        category: product.category || '',
        barcode: product.barcode || '',
        description: product.description || '',
      },
    })
  }

  // Merge changed fields into the form of the open dialog.
  const updateForm = (changes) => {
    setModal((current) => ({ ...current, data: { ...current.data, ...changes } }))
  }

  const save = async (event) => {
    event?.preventDefault()
    const form = modal.data
    const isCreate = modal.mode === 'create'

    const formErrors = validateProduct(form, modal.mode)
    setErrors(formErrors)
    if (Object.keys(formErrors).length) return

    let body
    if (isCreate) {
      body = buildCreateBody(form)
    } else {
      body = buildUpdateBody(form, modal.original)
      if (Object.keys(body).length === 0) {
        toast.info('No changes to save')
        setModal(null)
        return
      }
    }

    setSaving(true)
    try {
      let response
      if (isCreate) {
        response = await ProductsApi.create(body)
      } else {
        response = await ProductsApi.update(form.id, body)
      }
      toast.success(isCreate ? 'Product created' : 'Product updated', msgOf(response, response?.product?.name))
      setModal(null)
      load()
    } catch (error) {
      setErrors(fieldErrorsOf(error) || {})
      toast.error('Save failed', errMsg(error))
    } finally {
      setSaving(false)
    }
  }

  const confirmDelete = async () => {
    setDeleting(true)
    try {
      const response = await ProductsApi.remove(productToDelete.id)
      toast.success('Product deleted', msgOf(response))
      setProductToDelete(null)
      load()
    } catch (error) {
      toast.error('Delete failed', errMsg(error))
    } finally {
      setDeleting(false)
    }
  }

  const renderEmptyState = () => {
    const isFiltered = Boolean(searchText || categoryFilter)
    let message = 'The catalog is empty.'
    if (isFiltered) {
      message = 'Try adjusting your filters.'
    } else if (canWrite) {
      message = 'Add your first product to get started.'
    }
    return (
      <EmptyState
        icon={Package}
        title="No products found"
        message={message}
        action={!isFiltered && canWrite && (
          <Button variant="primary" icon={Plus} onClick={openCreate}>Add product</Button>
        )}
      />
    )
  }

  const renderProductRow = (product) => (
    <tr key={product.id}>
      <td>
        <div className="cell-strong">{product.name}</div>
        <div className="cell-sub">#{product.id}{product.barcode ? ` · ${product.barcode}` : ''}</div>
      </td>
      <td>
        {product.category
          ? <Badge tone="neutral">{product.category}</Badge>
          : <span className="faint">—</span>}
      </td>
      <td>{product.supplierName || product.supplierId || <span className="faint">—</span>}</td>
      <td className="num mono">{money(product.price)}</td>
      {showStockColumn && (
        <td className="num mono">
          {stockByProductId[product.id] != null
            ? num(stockByProductId[product.id])
            : <span className="faint">—</span>}
        </td>
      )}
      {canWrite && (
        <td>
          <div className="row" style={{ justifyContent: 'flex-end', gap: 4 }}>
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Edit"
              onClick={() => openEdit(product)}
            >
              <Pencil size={15} />
            </Button>
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Delete"
              onClick={() => setProductToDelete(product)}
              style={{ color: 'var(--danger)' }}
            >
              <Trash2 size={15} />
            </Button>
          </div>
        </td>
      )}
    </tr>
  )

  // Loading, error, empty list or the table itself.
  const renderTable = () => {
    if (loading) return <Loading label="Loading products…" />
    if (loadError) return <LoadError error={loadError} onRetry={load} what="products" />
    if (filteredProducts.length === 0) return renderEmptyState()

    const columns = [
      { label: 'Product' },
      { label: 'Category' },
      { label: 'Supplier' },
      { label: 'Price', num: true },
    ]
    if (showStockColumn) columns.push({ label: 'In stock', num: true })
    if (canWrite) columns.push({ label: '', width: 90 })

    return (
      <Table columns={columns}>
        {filteredProducts.map(renderProductRow)}
      </Table>
    )
  }

  // The form inside the add / edit dialog.
  const renderForm = () => {
    const form = modal.data
    const isCreate = modal.mode === 'create'
    return (
      <form onSubmit={save}>
        <div className="form-grid">
          <Field label="Name" full error={errors.name}>
            <Input
              autoFocus
              value={form.name}
              onChange={(event) => updateForm({ name: event.target.value })}
              required
            />
          </Field>
          <Field label="Category" error={errors.category}>
            <Input
              list="cats"
              value={form.category}
              onChange={(event) => updateForm({ category: event.target.value })}
            />
            <datalist id="cats">
              {categories.map((category) => <option key={category} value={category} />)}
            </datalist>
          </Field>
          <Field label="Barcode" hint="unique" error={errors.barcode}>
            <Input value={form.barcode} onChange={(event) => updateForm({ barcode: event.target.value })} />
          </Field>
          <Field label="Price (₹)" error={errors.price}>
            <Input
              type="number"
              step="0.01"
              min="0.01"
              value={form.price}
              onChange={(event) => updateForm({ price: event.target.value })}
              required
            />
          </Field>
          <Field label="Supplier" error={errors.supplierId}>
            {canSeeSuppliers ? (
              <Select
                value={form.supplierId || ''}
                onChange={(event) => updateForm({ supplierId: event.target.value })}
              >
                <option value="">— none —</option>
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
          {isCreate && (
            <>
              <Field label="Initial stock" error={errors.quantity}>
                <Input
                  type="number"
                  min="0"
                  value={form.quantity}
                  placeholder="0"
                  onChange={(event) => updateForm({ quantity: event.target.value })}
                />
              </Field>
              <Field label="Reorder level" hint="optional" error={errors.reorderLevel}>
                <Input
                  type="number"
                  min="0"
                  value={form.reorderLevel}
                  onChange={(event) => updateForm({ reorderLevel: event.target.value })}
                />
              </Field>
              <Field label="Max capacity" hint="optional" error={errors.maxCapacity}>
                <Input
                  type="number"
                  min="1"
                  value={form.maxCapacity}
                  onChange={(event) => updateForm({ maxCapacity: event.target.value })}
                />
              </Field>
            </>
          )}
          <Field label="Description" full error={errors.description}>
            <Textarea
              value={form.description || ''}
              onChange={(event) => updateForm({ description: event.target.value })}
            />
          </Field>
        </div>
        {isCreate ? (
          <p className="faint" style={{ fontSize: 12, margin: 0 }}>
            An inventory record is created automatically with the initial stock, reorder level and capacity.
          </p>
        ) : (
          <p className="faint" style={{ fontSize: 12, margin: 0 }}>
            Stock, reorder level and capacity are managed on the Inventory page.
          </p>
        )}
      </form>
    )
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Products</h2>
          <p>
            {num(totalProducts)} products in catalog
            {totalProducts > products.length && ` · showing the first ${num(products.length)}`}
            {!canWrite && ' · read-only'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={load} disabled={loading}>Refresh</Button>
          {canWrite && <Button variant="primary" icon={Plus} onClick={openCreate}>Add product</Button>}
        </div>
      </div>

      <div className="toolbar">
        <div className="search">
          <Search size={16} />
          <input
            placeholder="Search by name, barcode, supplier…"
            value={searchText}
            onChange={(event) => setSearchText(event.target.value)}
          />
        </div>
        <Select
          value={categoryFilter}
          onChange={(event) => setCategoryFilter(event.target.value)}
          style={{ maxWidth: 200 }}
        >
          <option value="">All categories</option>
          {categories.map((category) => <option key={category} value={category}>{category}</option>)}
        </Select>
      </div>

      <Card noBody>
        {renderTable()}
      </Card>

      <Modal
        open={!!modal}
        onClose={() => setModal(null)}
        size="lg"
        title={modal?.mode === 'create' ? 'Add product' : `Edit product #${modal?.data.id}`}
        footer={(
          <>
            <Button onClick={() => setModal(null)} disabled={saving}>Cancel</Button>
            <Button variant="primary" onClick={save} disabled={saving}>
              {saving ? 'Saving…' : 'Save product'}
            </Button>
          </>
        )}
      >
        {modal && renderForm()}
      </Modal>

      <ConfirmDialog
        open={!!productToDelete}
        onClose={() => setProductToDelete(null)}
        onConfirm={confirmDelete}
        busy={deleting}
        title="Delete product"
        message={
          `Delete "${productToDelete?.name}"? Its inventory record is removed as well. This cannot be undone.`
        }
      />
    </>
  )
}
