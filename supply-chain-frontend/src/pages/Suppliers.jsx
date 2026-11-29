import { useEffect, useMemo, useState } from 'react'
import { Plus, Search, Pencil, Trash2, Truck, Star, Mail, Phone, RefreshCw } from 'lucide-react'
import { Suppliers as SuppliersApi, errMsg, msgOf, fieldErrorsOf } from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea,
  Loading, EmptyState, LoadError, num,
} from '../components/ui.jsx'

const EMPTY_FORM = { id: '', name: '', contactPerson: '', email: '', phone: '', address: '', rating: '' }

// Optional text fields of a supplier.
const TEXT_FIELDS = ['contactPerson', 'email', 'phone', 'address']

const SUPPLIER_ID_PATTERN = /^[A-Za-z0-9._-]{1,50}$/
const STAR_COLOR = '#f59e0b'

// Any value as trimmed text (null and undefined become '').
function toText(value) {
  if (value == null) return ''
  return String(value).trim()
}

// True when the search text is empty or found in the supplier's name, id, email or contact person.
function matchesSearch(supplier, searchText) {
  if (!searchText) return true
  const text = `${supplier.name} ${supplier.id} ${supplier.email || ''} ${supplier.contactPerson || ''}`
  return text.toLowerCase().includes(searchText.toLowerCase())
}

// Checks the form. Returns { field: message }; an empty object means the form is valid.
function validateSupplier(form, mode) {
  const errors = {}
  if (!form.name?.trim()) errors.name = 'Name is required'
  if (form.rating !== '' && (Number(form.rating) < 0 || Number(form.rating) > 5)) {
    errors.rating = 'Between 0 and 5'
  }
  // An own id is optional and can only be chosen when creating.
  const id = (form.id || '').trim()
  if (mode === 'create' && id) {
    const isValidId = SUPPLIER_ID_PATTERN.test(id) && id !== '.' && id !== '..'
    if (!isValidId) errors.id = "Letters, digits, '.', '_' and '-' only (max 50), not '.' or '..'"
  }
  return errors
}

// POST body: the name plus only the optional fields the user filled in.
function buildCreateBody(form) {
  const body = { name: form.name.trim() }
  // A blank id is left out; the backend then assigns SUP-xxxx.
  if (form.id.trim()) body.id = form.id.trim()
  for (const field of TEXT_FIELDS) {
    const text = toText(form[field])
    if (text) body[field] = text
  }
  if (form.rating !== '') body.rating = Number(form.rating)
  return body
}

// PUT body: only the fields that changed ('' clears an optional field).
function buildUpdateBody(form, original) {
  const body = {}
  if (form.name.trim() !== toText(original.name)) body.name = form.name.trim()
  for (const field of TEXT_FIELDS) {
    const text = toText(form[field])
    if (text !== toText(original[field])) body[field] = text
  }
  if (form.rating !== '' && Number(form.rating) !== Number(original.rating)) {
    body.rating = Number(form.rating)
  }
  return body
}

// Five stars for a rating; they can be clicked when onRate is given.
function Stars({ value = 0, onRate, busy }) {
  const filledStars = Math.round(value || 0)
  return (
    <span className="row" style={{ gap: 2 }} title={onRate ? 'Click to rate' : `${value ?? 0} / 5`}>
      {[1, 2, 3, 4, 5].map((starNumber) => {
        const isFilled = starNumber <= filledStars
        const star = (
          <Star
            size={14}
            fill={isFilled ? STAR_COLOR : 'none'}
            color={isFilled ? STAR_COLOR : 'var(--border-strong)'}
          />
        )
        if (!onRate) {
          return <span key={starNumber} style={{ display: 'flex' }}>{star}</span>
        }
        return (
          <button
            key={starNumber}
            type="button"
            disabled={busy}
            onClick={() => onRate(starNumber)}
            style={{ border: 'none', background: 'none', padding: 0, cursor: 'pointer', display: 'flex' }}
            aria-label={`Rate ${starNumber}`}
          >
            {star}
          </button>
        )
      })}
      <span className="mono faint" style={{ marginLeft: 4, fontSize: 12 }}>
        {value != null ? Number(value).toFixed(1) : '—'}
      </span>
    </span>
  )
}

export default function Suppliers() {
  const toast = useToast()
  const { can } = useAuth()
  const canWrite = can(AUTHZ.CATALOG_WRITE)

  const [suppliers, setSuppliers] = useState([])
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState(null)
  const [searchText, setSearchText] = useState('')
  // Add / edit dialog: null when closed, otherwise { mode: 'create' | 'edit', original, data }.
  const [modal, setModal] = useState(null)
  const [errors, setErrors] = useState({})
  const [saving, setSaving] = useState(false)
  const [supplierToDelete, setSupplierToDelete] = useState(null)
  const [deleting, setDeleting] = useState(false)
  // Id of the supplier whose rating is being saved right now.
  const [ratingSupplierId, setRatingSupplierId] = useState(null)

  const load = async () => {
    setLoading(true)
    setLoadError(null)
    try {
      setSuppliers(await SuppliersApi.list())
    } catch (error) {
      setLoadError(error)
      toast.error('Failed to load suppliers', errMsg(error))
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    load()
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  const filteredSuppliers = useMemo(() => {
    return suppliers.filter((supplier) => matchesSearch(supplier, searchText))
  }, [suppliers, searchText])

  const openCreate = () => {
    setErrors({})
    setModal({ mode: 'create', data: { ...EMPTY_FORM } })
  }

  const openEdit = (supplier) => {
    setErrors({})
    setModal({
      mode: 'edit',
      original: supplier,
      data: { ...EMPTY_FORM, ...supplier, rating: supplier.rating ?? '' },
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

    const formErrors = validateSupplier(form, modal.mode)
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
        response = await SuppliersApi.create(body)
      } else {
        response = await SuppliersApi.update(form.id, body)
      }
      const savedId = response?.supplier?.id
      const fallbackMessage = savedId ? `Supplier ${savedId}` : ''
      toast.success(isCreate ? 'Supplier created' : 'Supplier updated', msgOf(response, fallbackMessage))
      setModal(null)
      load()
    } catch (error) {
      setErrors(fieldErrorsOf(error) || {})
      toast.error('Save failed', errMsg(error))
    } finally {
      setSaving(false)
    }
  }

  const rate = async (supplier, value) => {
    setRatingSupplierId(supplier.id)
    try {
      const response = await SuppliersApi.updateRating(supplier.id, value)
      // Show the rating the server stored, if it sent one back.
      const savedRating = response?.supplier?.rating ?? response?.rating ?? value
      setSuppliers((list) => list.map((item) => {
        if (item.id === supplier.id) return { ...item, rating: savedRating }
        return item
      }))
      toast.success('Rating updated', `${supplier.name}: ${value} / 5`)
    } catch (error) {
      toast.error('Rating failed', errMsg(error))
    } finally {
      setRatingSupplierId(null)
    }
  }

  const confirmDelete = async () => {
    setDeleting(true)
    try {
      const response = await SuppliersApi.remove(supplierToDelete.id)
      toast.success('Supplier deleted', msgOf(response))
      setSupplierToDelete(null)
      load()
    } catch (error) {
      toast.error('Delete failed', errMsg(error))
    } finally {
      setDeleting(false)
    }
  }

  const renderEmptyState = () => {
    let message = 'No suppliers yet.'
    if (searchText) {
      message = 'Try another search.'
    } else if (canWrite) {
      message = 'Add your first supplier.'
    }
    return (
      <EmptyState
        icon={Truck}
        title="No suppliers found"
        message={message}
        action={!searchText && canWrite && (
          <Button variant="primary" icon={Plus} onClick={openCreate}>Add supplier</Button>
        )}
      />
    )
  }

  const renderSupplierRow = (supplier) => (
    <tr key={supplier.id}>
      <td>
        <div className="cell-strong">{supplier.name}</div>
        <div className="cell-sub">
          {supplier.id}
          {supplier.contactPerson ? ` · ${supplier.contactPerson}` : ''}
        </div>
      </td>
      <td>
        <div className="row" style={{ gap: 14, flexWrap: 'wrap' }}>
          {supplier.email && (
            <span className="row faint" style={{ gap: 5, fontSize: 12.5 }}>
              <Mail size={13} />
              {supplier.email}
            </span>
          )}
          {supplier.phone && (
            <span className="row faint" style={{ gap: 5, fontSize: 12.5 }}>
              <Phone size={13} />
              {supplier.phone}
            </span>
          )}
          {!supplier.email && !supplier.phone && <span className="faint">—</span>}
        </div>
      </td>
      <td>
        <Stars
          value={supplier.rating}
          onRate={canWrite ? (value) => rate(supplier, value) : null}
          busy={ratingSupplierId === supplier.id}
        />
      </td>
      {canWrite && (
        <td>
          <div className="row" style={{ justifyContent: 'flex-end', gap: 4 }}>
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Edit"
              onClick={() => openEdit(supplier)}
            >
              <Pencil size={15} />
            </Button>
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="Delete"
              onClick={() => setSupplierToDelete(supplier)}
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
    if (loading) return <Loading label="Loading suppliers…" />
    if (loadError) return <LoadError error={loadError} onRetry={load} what="suppliers" />
    if (filteredSuppliers.length === 0) return renderEmptyState()

    const columns = [{ label: 'Supplier' }, { label: 'Contact' }, { label: 'Rating' }]
    if (canWrite) columns.push({ label: '', width: 90 })

    return (
      <Table columns={columns}>
        {filteredSuppliers.map(renderSupplierRow)}
      </Table>
    )
  }

  // The form inside the add / edit dialog.
  const renderForm = () => {
    const form = modal.data
    const isEdit = modal.mode === 'edit'
    return (
      <form onSubmit={save}>
        <div className="form-grid">
          <Field
            label="Supplier ID"
            hint={isEdit ? '(read-only)' : 'optional — auto SUP-xxxx'}
            error={errors.id}
          >
            <Input
              value={form.id}
              disabled={isEdit}
              placeholder="auto"
              onChange={(event) => updateForm({ id: event.target.value })}
            />
          </Field>
          <Field label="Name" error={errors.name}>
            <Input
              autoFocus
              value={form.name}
              onChange={(event) => updateForm({ name: event.target.value })}
              required
            />
          </Field>
          <Field label="Contact person" error={errors.contactPerson}>
            <Input
              value={form.contactPerson || ''}
              onChange={(event) => updateForm({ contactPerson: event.target.value })}
            />
          </Field>
          <Field label="Rating" hint="0–5" error={errors.rating}>
            <Input
              type="number"
              step="0.1"
              min="0"
              max="5"
              value={form.rating}
              onChange={(event) => updateForm({ rating: event.target.value })}
            />
          </Field>
          <Field label="Email" error={errors.email}>
            <Input
              type="email"
              value={form.email || ''}
              onChange={(event) => updateForm({ email: event.target.value })}
            />
          </Field>
          <Field label="Phone" error={errors.phone}>
            <Input value={form.phone || ''} onChange={(event) => updateForm({ phone: event.target.value })} />
          </Field>
          <Field label="Address" full error={errors.address}>
            <Textarea
              value={form.address || ''}
              onChange={(event) => updateForm({ address: event.target.value })}
            />
          </Field>
        </div>
      </form>
    )
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Suppliers</h2>
          <p>{num(suppliers.length)} suppliers{!canWrite && ' · read-only'}</p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={load} disabled={loading}>Refresh</Button>
          {canWrite && <Button variant="primary" icon={Plus} onClick={openCreate}>Add supplier</Button>}
        </div>
      </div>

      <div className="toolbar">
        <div className="search">
          <Search size={16} />
          <input
            placeholder="Search suppliers…"
            value={searchText}
            onChange={(event) => setSearchText(event.target.value)}
          />
        </div>
      </div>

      <Card noBody>
        {renderTable()}
      </Card>

      <Modal
        open={!!modal}
        onClose={() => setModal(null)}
        size="lg"
        title={modal?.mode === 'create' ? 'Add supplier' : `Edit supplier ${modal?.data.id}`}
        footer={(
          <>
            <Button onClick={() => setModal(null)} disabled={saving}>Cancel</Button>
            <Button variant="primary" onClick={save} disabled={saving}>
              {saving ? 'Saving…' : 'Save supplier'}
            </Button>
          </>
        )}
      >
        {modal && renderForm()}
      </Modal>

      <ConfirmDialog
        open={!!supplierToDelete}
        onClose={() => setSupplierToDelete(null)}
        onConfirm={confirmDelete}
        busy={deleting}
        title="Delete supplier"
        message={
          `Delete "${supplierToDelete?.name}"? Suppliers still referenced by products cannot be deleted.`
        }
      />
    </>
  )
}
