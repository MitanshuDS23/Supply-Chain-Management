import { useEffect, useRef, useState } from 'react'
import {
  Plus, Receipt, Eye, CreditCard, Ban, RefreshCw, Wallet, AlertOctagon, CheckCircle2, Search, CalendarClock,
} from 'lucide-react'
import { Invoices as InvoicesApi, errMsg, msgOf } from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import { useClampPage, useDebounced, useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea, Select, Pager, KV, SectionLabel, Stat,
  Loading, EmptyState, LoadError, Badge, StatusBadge, money, num, dt, dtTime, humanize, isoDate,
} from '../components/ui.jsx'

const STATUSES = ['ISSUED', 'PARTIALLY_PAID', 'PAID', 'OVERDUE', 'CANCELLED']
const TYPES = ['SALES', 'PURCHASE']
const METHODS = ['CARD', 'BANK_TRANSFER', 'CASH', 'UPI', 'CHEQUE']
// Statuses in which a payment can still be recorded.
const PAYABLE = ['ISSUED', 'PARTIALLY_PAID', 'OVERDUE']
const PAGE_SIZE = 15

const TABLE_COLUMNS = [
  { label: 'Invoice' },
  { label: 'Type' },
  { label: 'Party' },
  { label: 'Total', num: true },
  { label: 'Paid', num: true },
  { label: 'Balance', num: true },
  { label: 'Status' },
  { label: 'Due' },
  { label: '', width: 120 },
]
const PAYMENT_COLUMNS = [
  { label: 'Date' },
  { label: 'Method' },
  { label: 'Reference' },
  { label: 'By' },
  { label: 'Amount', num: true },
]

// An amount rounded to 2 decimals.
function round2(amount) {
  return Math.round((Number(amount) + Number.EPSILON) * 100) / 100
}

// Tax rate as text, for example "18.0%". The rate is a fraction (0.18); a percentage (18) is accepted too.
function taxRateText(rate) {
  if (rate == null) return '—'
  const percent = Number(rate) <= 1 ? Number(rate) * 100 : Number(rate)
  return `${percent.toFixed(1)}%`
}

// What an invoice belongs to, for example "Order #12" or "PO #5"; null when it has no reference.
function referenceText(invoice) {
  if (invoice.orderId) return `Order #${invoice.orderId}`
  if (invoice.purchaseOrderId) return `PO #${invoice.purchaseOrderId}`
  return null
}

// Summary for parties (CUSTOMER / SUPPLIER), who cannot call /invoices/summary:
// added up from their own invoices. Cancelled invoices do not count towards the totals.
function summarize(invoices) {
  const summary = { totalInvoiced: 0, totalPaid: 0, totalOutstanding: 0, overdueCount: 0 }
  for (const invoice of invoices) {
    if (invoice.status === 'OVERDUE') summary.overdueCount++
    if (invoice.status === 'CANCELLED') continue
    summary.totalInvoiced += Number(invoice.totalAmount || 0)
    summary.totalPaid += Number(invoice.amountPaid || 0)
    summary.totalOutstanding += Number(invoice.balanceDue || 0)
  }
  return summary
}

// What is wrong with the "New invoice" form, as { title }; null when it is valid.
function findInvoiceProblem(form) {
  if (!form.partyId.trim()) return { title: 'Party is required' }
  if (!(Number(form.subtotal) > 0)) return { title: 'Subtotal must be greater than 0' }
  if (form.taxRate !== '' && (Number(form.taxRate) < 0 || Number(form.taxRate) > 1)) {
    return { title: 'Tax rate is a fraction between 0 and 1 (e.g. 0.18)' }
  }
  return null
}

// POST body for a new invoice; an empty optional field is sent as null.
function buildInvoiceBody(form) {
  // A sales invoice may refer to an order, a purchase invoice to a purchase order.
  let orderId = null
  if (form.type === 'SALES' && form.orderId) orderId = Number(form.orderId)
  let purchaseOrderId = null
  if (form.type === 'PURCHASE' && form.purchaseOrderId) purchaseOrderId = Number(form.purchaseOrderId)

  return {
    type: form.type,
    partyId: form.partyId.trim(),
    subtotal: round2(form.subtotal),
    orderId,
    purchaseOrderId,
    taxRate: form.taxRate === '' ? null : Number(form.taxRate),
    dueDate: form.dueDate || null,
    notes: form.notes.trim() || null,
  }
}

// What is wrong with the payment form, as { title, detail }; null when it is valid.
function findPaymentProblem(form) {
  const amount = round2(form.amount)
  if (!(amount > 0)) return { title: 'Amount must be greater than 0' }
  const balanceDue = form.invoice.balanceDue
  if (balanceDue != null && amount > Number(balanceDue)) {
    return { title: 'Amount exceeds the balance due', detail: money(balanceDue) }
  }
  return null
}

// POST body for a payment; the reference is optional.
function buildPaymentBody(form) {
  return {
    amount: round2(form.amount),
    method: form.method,
    reference: form.reference.trim() || null,
  }
}

export default function Invoices() {
  const toast = useToast()
  const { can } = useAuth()
  const isFinance = can(AUTHZ.FINANCE)

  const [statusFilter, setStatusFilter] = useState('')
  const [typeFilter, setTypeFilter] = useState('')
  // Text typed in the party search box, and the same text a moment after the user stopped typing.
  const [partyInput, setPartyInput] = useState('')
  const partyFilter = useDebounced(partyInput.trim(), 350)
  const [page, setPage] = useState(0)
  const [summary, setSummary] = useState(null)
  // Invoice shown in the detail dialog (null when closed).
  const [viewedInvoice, setViewedInvoice] = useState(null)
  // Id of that invoice; answers that arrive late for another invoice are dropped.
  const viewedInvoiceId = useRef(null)
  // Payments of the viewed invoice (null while loading).
  const [payments, setPayments] = useState(null)
  // Form of the "New invoice" dialog (null when closed).
  const [newInvoice, setNewInvoice] = useState(null)
  // "Record payment" dialog: null when closed, otherwise { invoice, amount, method, reference }.
  const [paymentForm, setPaymentForm] = useState(null)
  const [invoiceToCancel, setInvoiceToCancel] = useState(null)
  const [busy, setBusy] = useState(false)

  const loadInvoices = () => {
    return InvoicesApi.list({
      status: statusFilter,
      type: typeFilter,
      // Only finance can filter by party.
      partyId: isFinance ? partyFilter : undefined,
      page,
      size: PAGE_SIZE,
    })
  }
  const { data, loading, error, reload } = useLoader(
    loadInvoices,
    [statusFilter, typeFilter, partyFilter, page],
    { onError: (loadError) => toast.error('Failed to load invoices', errMsg(loadError)) },
  )

  useClampPage(data, page, setPage)

  const loadSummary = async () => {
    try {
      if (isFinance) {
        setSummary(await InvoicesApi.summary())
      } else {
        // Parties cannot call /summary: add up their own invoices (billing caps the page size at 100).
        const ownInvoices = await InvoicesApi.list({ page: 0, size: 100 })
        setSummary(summarize(ownInvoices.items))
      }
    } catch {
      setSummary(null)
    }
  }

  useEffect(() => {
    loadSummary()
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  const refreshAll = () => {
    reload()
    loadSummary()
  }

  // ---------- view ----------
  const closeView = () => {
    viewedInvoiceId.current = null
    setViewedInvoice(null)
  }

  // Load the invoice and its payments for the detail dialog.
  const loadDetail = async (invoiceId) => {
    const [invoiceResult, paymentsResult] = await Promise.allSettled([
      InvoicesApi.get(invoiceId),
      InvoicesApi.payments(invoiceId),
    ])
    // The dialog was closed or shows another invoice by now: drop this answer.
    if (viewedInvoiceId.current !== invoiceId) return
    if (invoiceResult.status === 'fulfilled') setViewedInvoice(invoiceResult.value)
    setPayments(paymentsResult.status === 'fulfilled' ? paymentsResult.value : [])
  }

  const openView = (invoice) => {
    viewedInvoiceId.current = invoice.id
    setViewedInvoice(invoice)
    setPayments(null)
    loadDetail(invoice.id)
  }

  // After a payment or cancellation: reload the list and the summary,
  // and the dialog too if it shows that invoice.
  const afterChange = (invoice) => {
    refreshAll()
    if (viewedInvoiceId.current === invoice.id) loadDetail(invoice.id)
  }

  // ---------- create ----------
  const openCreate = () => {
    setNewInvoice({
      type: 'SALES',
      partyId: '',
      subtotal: '',
      orderId: '',
      purchaseOrderId: '',
      taxRate: '',
      dueDate: isoDate(30),
      notes: '',
    })
  }

  const updateNewInvoice = (changes) => setNewInvoice({ ...newInvoice, ...changes })

  // Tax rate for the estimate in the dialog; an empty field means the default of 0.18.
  let previewTaxRate = 0.18
  if (newInvoice && newInvoice.taxRate !== '') previewTaxRate = Number(newInvoice.taxRate)

  const saveNewInvoice = async () => {
    const problem = findInvoiceProblem(newInvoice)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const body = buildInvoiceBody(newInvoice)

    setBusy(true)
    try {
      const response = await InvoicesApi.create(body)
      // The answer is { message, invoice } or the invoice itself.
      const created = response?.invoice ?? response
      let detail = msgOf(response)
      if (created?.invoiceNumber) detail = `${created.invoiceNumber} · ${money(created.totalAmount)}`
      toast.success('Invoice created', detail)
      setNewInvoice(null)
      refreshAll()
    } catch (createError) {
      toast.error('Could not create invoice', errMsg(createError))
    } finally {
      setBusy(false)
    }
  }

  // ---------- payment ----------
  const openPay = (invoice) => {
    // The amount starts at the full balance that is still due.
    setPaymentForm({ invoice, amount: String(invoice.balanceDue ?? ''), method: 'UPI', reference: '' })
  }

  const updatePayment = (changes) => setPaymentForm({ ...paymentForm, ...changes })

  const savePayment = async () => {
    const problem = findPaymentProblem(paymentForm)
    if (problem) {
      toast.error(problem.title, problem.detail)
      return
    }
    const invoice = paymentForm.invoice
    const amount = round2(paymentForm.amount)

    setBusy(true)
    try {
      const response = await InvoicesApi.pay(invoice.id, buildPaymentBody(paymentForm))
      toast.success('Payment recorded', msgOf(response, `${money(amount)} on ${invoice.invoiceNumber}`))
      setPaymentForm(null)
      afterChange(invoice)
    } catch (payError) {
      toast.error('Payment failed', errMsg(payError))
    } finally {
      setBusy(false)
    }
  }

  const cancelInvoice = async () => {
    setBusy(true)
    try {
      const response = await InvoicesApi.cancel(invoiceToCancel.id)
      toast.success('Invoice cancelled', msgOf(response, invoiceToCancel.invoiceNumber))
      setInvoiceToCancel(null)
      afterChange(invoiceToCancel)
    } catch (cancelError) {
      toast.error('Could not cancel', errMsg(cancelError))
    } finally {
      setBusy(false)
    }
  }

  // Runs the overdue check on the server and shows how many invoices it marked.
  const overdueCheck = async () => {
    setBusy(true)
    try {
      const response = await InvoicesApi.overdueCheck()
      let fallbackMessage = ''
      if (response?.markedOverdue != null) {
        fallbackMessage = `${response.markedOverdue} invoice(s) marked overdue`
      }
      toast.success('Overdue check complete', msgOf(response, fallbackMessage))
      refreshAll()
    } catch (checkError) {
      toast.error('Overdue check failed', errMsg(checkError))
    } finally {
      setBusy(false)
    }
  }

  // Finance may record a payment while an amount is still due.
  const canPay = (invoice) => {
    return isFinance && PAYABLE.includes(invoice.status) && Number(invoice.balanceDue ?? 1) > 0
  }

  // Finance may cancel an invoice that is not paid or cancelled and has no payment yet.
  const canCancelInvoice = (invoice) => {
    const hasPayments = Number(invoice.amountPaid) > 0
    return isFinance && invoice.status !== 'CANCELLED' && invoice.status !== 'PAID' && !hasPayments
  }

  // The four tiles at the top. The finance summary has receivables (SALES) at the top level and
  // reports payables (PURCHASE) separately; the summary of a party only has its own totals.
  const renderSummary = () => {
    const payables = summary.payables
    if (payables) {
      return (
        <div className="stat-grid">
          <Stat
            icon={Receipt}
            tone="primary"
            label="Invoiced to customers"
            value={money(summary.totalInvoiced)}
            foot={`${money(summary.totalPaid)} received`}
          />
          <Stat
            icon={CheckCircle2}
            tone="success"
            label="Outstanding receivables"
            value={money(summary.totalOutstanding)}
            foot="due from customers"
          />
          <Stat
            icon={Wallet}
            tone="warning"
            label="Outstanding payables"
            value={money(payables.totalOutstanding)}
            foot={`${money(payables.totalInvoiced)} billed by suppliers`}
          />
          <Stat
            icon={AlertOctagon}
            tone="danger"
            label="Overdue"
            value={num(summary.overdueCount)}
            foot="past due date"
          />
        </div>
      )
    }

    let paidFoot = ''
    if (summary.countsByStatus) paidFoot = `${num(summary.countsByStatus.PAID || 0)} fully paid`
    return (
      <div className="stat-grid">
        <Stat
          icon={Receipt}
          tone="primary"
          label="Total invoiced"
          value={money(summary.totalInvoiced)}
          foot="excluding cancelled"
        />
        <Stat
          icon={CheckCircle2}
          tone="success"
          label="Total paid"
          value={money(summary.totalPaid)}
          foot={paidFoot}
        />
        <Stat
          icon={Wallet}
          tone="warning"
          label="Outstanding"
          value={money(summary.totalOutstanding)}
          foot=""
        />
        <Stat
          icon={AlertOctagon}
          tone="danger"
          label="Overdue"
          value={num(summary.overdueCount)}
          foot="past due date"
        />
      </div>
    )
  }

  const renderInvoiceRow = (invoice) => {
    const hasBalance = Number(invoice.balanceDue) > 0
    const isOverdue = invoice.status === 'OVERDUE'
    return (
      <tr key={invoice.id}>
        <td>
          <div className="cell-strong mono">{invoice.invoiceNumber || `#${invoice.id}`}</div>
          <div className="cell-sub">{referenceText(invoice) || dt(invoice.issueDate)}</div>
        </td>
        <td><StatusBadge status={invoice.type} /></td>
        <td>{invoice.partyId}</td>
        <td className="num mono">{money(invoice.totalAmount)}</td>
        <td className="num mono">{money(invoice.amountPaid)}</td>
        <td className="num mono cell-strong" style={{ color: hasBalance ? 'var(--text)' : 'var(--success)' }}>
          {money(invoice.balanceDue)}
        </td>
        <td><StatusBadge status={invoice.status} /></td>
        <td className="faint" style={{ fontSize: 12.5, color: isOverdue ? 'var(--danger)' : undefined }}>
          {dt(invoice.dueDate)}
        </td>
        <td>
          <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
            {canPay(invoice) && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title="Record payment"
                onClick={() => openPay(invoice)}
                style={{ color: 'var(--success)' }}
              >
                <CreditCard size={15} />
              </Button>
            )}
            {canCancelInvoice(invoice) && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title="Cancel invoice"
                onClick={() => setInvoiceToCancel(invoice)}
                style={{ color: 'var(--danger)' }}
              >
                <Ban size={15} />
              </Button>
            )}
            <Button
              variant="ghost"
              size="sm"
              className="btn-icon"
              title="View"
              onClick={() => openView(invoice)}
            >
              <Eye size={15} />
            </Button>
          </div>
        </td>
      </tr>
    )
  }

  // Loading, error, empty list or the table itself.
  const renderTable = () => {
    if (loading && (!data || error)) return <Loading label="Loading invoices…" />
    if (error) return <LoadError error={error} onRetry={reload} what="invoices" />
    if (!data?.items.length) {
      return (
        <EmptyState
          icon={Receipt}
          title="No invoices"
          message={statusFilter || typeFilter || partyFilter
            ? 'Try adjusting the filters.'
            : 'Invoices are raised automatically for confirmed orders and received purchase orders.'}
        />
      )
    }
    return (
      <>
        <Table columns={TABLE_COLUMNS}>
          {data.items.map(renderInvoiceRow)}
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

  // Payments inside the invoice dialog: loading text, "none" text or the table.
  const renderPayments = () => {
    if (payments == null) return <p className="faint" style={{ fontSize: 13 }}>Loading…</p>
    if (payments.length === 0) {
      return <p className="faint" style={{ fontSize: 13, margin: 0 }}>No payments recorded.</p>
    }
    return (
      <Table columns={PAYMENT_COLUMNS}>
        {payments.map((payment) => (
          <tr key={payment.id}>
            <td className="faint" style={{ fontSize: 12.5 }}>{dtTime(payment.paidAt)}</td>
            <td><Badge tone="neutral">{humanize(payment.method)}</Badge></td>
            <td className="mono" style={{ fontSize: 12.5 }}>{payment.reference || '—'}</td>
            <td style={{ fontSize: 12.5 }}>{payment.recordedBy || '—'}</td>
            <td className="num mono cell-strong">{money(payment.amount)}</td>
          </tr>
        ))}
      </Table>
    )
  }

  // The content of the invoice dialog.
  const renderInvoiceDetail = () => {
    const amountColumns = [
      { label: 'Subtotal', num: true },
      { label: `Tax (${taxRateText(viewedInvoice.taxRate)})`, num: true },
      { label: 'Total', num: true },
      { label: 'Paid', num: true },
      { label: 'Balance due', num: true },
    ]
    return (
      <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
        <div className="kpi-inline">
          <KV label="Status"><StatusBadge status={viewedInvoice.status} /></KV>
          <KV label="Type">
            <Badge tone={viewedInvoice.type === 'SALES' ? 'primary' : 'info'}>
              {humanize(viewedInvoice.type)}
            </Badge>
          </KV>
          <KV label="Party">{viewedInvoice.partyId}</KV>
          <KV label="Reference">{referenceText(viewedInvoice) || '—'}</KV>
          <KV label="Issued">{dt(viewedInvoice.issueDate || viewedInvoice.createdAt)}</KV>
          <KV label="Due">{dt(viewedInvoice.dueDate)}</KV>
        </div>
        <Table columns={amountColumns}>
          <tr>
            <td className="num mono">{money(viewedInvoice.subtotal)}</td>
            <td className="num mono">{money(viewedInvoice.taxAmount)}</td>
            <td className="num mono cell-strong">{money(viewedInvoice.totalAmount)}</td>
            <td className="num mono">{money(viewedInvoice.amountPaid)}</td>
            <td className="num mono cell-strong">{money(viewedInvoice.balanceDue)}</td>
          </tr>
        </Table>
        {viewedInvoice.notes && <div className="inline-note">{viewedInvoice.notes}</div>}
        <div>
          <SectionLabel>Payments</SectionLabel>
          {renderPayments()}
        </div>
      </div>
    )
  }

  // The form inside the "New invoice" dialog, with an estimate of the total below it.
  const renderNewInvoiceForm = () => {
    const form = newInvoice
    const isSales = form.type === 'SALES'
    const subtotal = Number(form.subtotal)
    const estimatedTotal = money(round2(subtotal * (1 + previewTaxRate)))
    const estimatedTax = money(round2(subtotal * previewTaxRate))
    const taxText = taxRateText(previewTaxRate)
    return (
      <>
        <div className="form-grid">
          <Field label="Type">
            <Select value={form.type} onChange={(event) => updateNewInvoice({ type: event.target.value })}>
              {TYPES.map((type) => <option key={type} value={type}>{humanize(type)}</option>)}
            </Select>
          </Field>
          <Field label="Party" hint={isSales ? 'customer username' : 'supplier id'}>
            <Input
              value={form.partyId}
              placeholder={isSales ? 'customer' : 'SUP-1001'}
              onChange={(event) => updateNewInvoice({ partyId: event.target.value })}
              required
            />
          </Field>
          <Field label="Subtotal (₹)">
            <Input
              type="number"
              min="0.01"
              step="0.01"
              value={form.subtotal}
              onChange={(event) => updateNewInvoice({ subtotal: event.target.value })}
              required
            />
          </Field>
          <Field label="Tax rate" hint="fraction, blank = default 0.18">
            <Input
              type="number"
              min="0"
              max="1"
              step="0.01"
              placeholder="0.18"
              value={form.taxRate}
              onChange={(event) => updateNewInvoice({ taxRate: event.target.value })}
            />
          </Field>
          {isSales ? (
            <Field label="Order ID" hint="optional">
              <Input
                type="number"
                min="1"
                value={form.orderId}
                onChange={(event) => updateNewInvoice({ orderId: event.target.value })}
              />
            </Field>
          ) : (
            <Field label="Purchase order ID" hint="optional">
              <Input
                type="number"
                min="1"
                value={form.purchaseOrderId}
                onChange={(event) => updateNewInvoice({ purchaseOrderId: event.target.value })}
              />
            </Field>
          )}
          <Field label="Due date">
            <Input
              type="date"
              value={form.dueDate}
              onChange={(event) => updateNewInvoice({ dueDate: event.target.value })}
            />
          </Field>
          <Field label="Notes" full>
            <Textarea
              value={form.notes}
              onChange={(event) => updateNewInvoice({ notes: event.target.value })}
            />
          </Field>
        </div>
        {subtotal > 0 && (
          <div className="alert alert-info" style={{ marginBottom: 0 }}>
            Estimated total {estimatedTotal} (tax {estimatedTax} at {taxText}) — the server computes the final
            amounts.
          </div>
        )}
      </>
    )
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Invoices</h2>
          <p>
            {isFinance
              ? 'Sales and purchase invoices, payments and receivables'
              : 'Your invoices and payments'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={refreshAll} disabled={loading}>Refresh</Button>
          {isFinance && (
            <Button icon={CalendarClock} onClick={overdueCheck} disabled={busy}>Run overdue check</Button>
          )}
          {isFinance && <Button variant="primary" icon={Plus} onClick={openCreate}>New invoice</Button>}
        </div>
      </div>

      {summary && renderSummary()}

      <div className="toolbar">
        <Select
          value={statusFilter}
          onChange={(event) => {
            setStatusFilter(event.target.value)
            setPage(0)
          }}
          style={{ maxWidth: 190 }}
        >
          <option value="">All statuses</option>
          {STATUSES.map((status) => <option key={status} value={status}>{humanize(status)}</option>)}
        </Select>
        <Select
          value={typeFilter}
          onChange={(event) => {
            setTypeFilter(event.target.value)
            setPage(0)
          }}
          style={{ maxWidth: 160 }}
        >
          <option value="">All types</option>
          {TYPES.map((type) => <option key={type} value={type}>{humanize(type)}</option>)}
        </Select>
        {isFinance && (
          <div className="search" style={{ maxWidth: 240 }}>
            <Search size={16} />
            <input
              placeholder="Party (username / supplier id)"
              value={partyInput}
              onChange={(event) => {
                setPartyInput(event.target.value)
                setPage(0)
              }}
            />
          </div>
        )}
      </div>

      <Card noBody>
        {renderTable()}
      </Card>

      {/* View */}
      <Modal
        open={!!viewedInvoice}
        onClose={closeView}
        size="lg"
        title={viewedInvoice ? `Invoice ${viewedInvoice.invoiceNumber || '#' + viewedInvoice.id}` : ''}
        footer={viewedInvoice && (
          <>
            <Button onClick={closeView}>Close</Button>
            <div className="spacer" />
            {canCancelInvoice(viewedInvoice) && (
              <Button icon={Ban} onClick={() => setInvoiceToCancel(viewedInvoice)}>Cancel invoice</Button>
            )}
            {canPay(viewedInvoice) && (
              <Button variant="primary" icon={CreditCard} onClick={() => openPay(viewedInvoice)}>
                Record payment
              </Button>
            )}
          </>
        )}
      >
        {viewedInvoice && renderInvoiceDetail()}
      </Modal>

      {/* Create */}
      <Modal
        open={!!newInvoice}
        onClose={() => setNewInvoice(null)}
        size="lg"
        title="New invoice"
        footer={(
          <>
            <Button onClick={() => setNewInvoice(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" onClick={saveNewInvoice} disabled={busy}>
              {busy ? 'Saving…' : 'Create invoice'}
            </Button>
          </>
        )}
      >
        {newInvoice && renderNewInvoiceForm()}
      </Modal>

      {/* Payment */}
      <Modal
        open={!!paymentForm}
        onClose={() => setPaymentForm(null)}
        title={paymentForm ? `Record payment · ${paymentForm.invoice.invoiceNumber}` : ''}
        footer={(
          <>
            <Button onClick={() => setPaymentForm(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" icon={CreditCard} onClick={savePayment} disabled={busy}>
              {busy ? 'Saving…' : 'Record payment'}
            </Button>
          </>
        )}
      >
        {paymentForm && (
          <div className="form-grid">
            <Field label="Amount (₹)" hint={`balance ${money(paymentForm.invoice.balanceDue)}`}>
              <Input
                type="number"
                min="0.01"
                step="0.01"
                max={paymentForm.invoice.balanceDue ?? undefined}
                value={paymentForm.amount}
                onChange={(event) => updatePayment({ amount: event.target.value })}
                autoFocus
              />
            </Field>
            <Field label="Method">
              <Select
                value={paymentForm.method}
                onChange={(event) => updatePayment({ method: event.target.value })}
              >
                {METHODS.map((method) => <option key={method} value={method}>{humanize(method)}</option>)}
              </Select>
            </Field>
            <Field label="Reference" full hint="optional">
              <Input
                placeholder="UTR / cheque no."
                value={paymentForm.reference}
                onChange={(event) => updatePayment({ reference: event.target.value })}
              />
            </Field>
          </div>
        )}
      </Modal>

      <ConfirmDialog
        open={!!invoiceToCancel}
        onClose={() => setInvoiceToCancel(null)}
        onConfirm={cancelInvoice}
        busy={busy}
        confirmText="Cancel invoice"
        title="Cancel invoice"
        message={
          `Cancel ${invoiceToCancel?.invoiceNumber}? Invoices with recorded payments cannot be cancelled.`
        }
      />
    </>
  )
}
