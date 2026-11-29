import { useState } from 'react'
import {
  Plus, Route, Search, Eye, UserPlus, Navigation, XCircle, RefreshCw, MapPin, PackageSearch,
} from 'lucide-react'
import {
  Shipments as ShipmentsApi, Orders as OrdersApi, Warehouses as WarehousesApi,
  errMsg, msgOf, isNotFound,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import { useClampPage, useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Textarea, Select, Pager, KV, SectionLabel,
  Timeline, Loading, EmptyState, LoadError, StatusBadge, dt, dtTime, humanize, isoDate,
} from '../components/ui.jsx'

const STATUSES = [
  'PENDING', 'ASSIGNED', 'DISPATCHED', 'IN_TRANSIT', 'OUT_FOR_DELIVERY', 'DELIVERED', 'FAILED', 'CANCELLED',
]
// Contract flow: PENDING → ASSIGNED → DISPATCHED → IN_TRANSIT → OUT_FOR_DELIVERY → DELIVERED;
// FAILED from DISPATCHED..OUT_FOR_DELIVERY (FAILED → ASSIGNED retry); CANCELLED before DISPATCHED.
const NEXT_STATUSES = {
  ASSIGNED: ['DISPATCHED'],
  DISPATCHED: ['IN_TRANSIT', 'FAILED'],
  IN_TRANSIT: ['OUT_FOR_DELIVERY', 'FAILED'],
  OUT_FOR_DELIVERY: ['DELIVERED', 'FAILED'],
  FAILED: ['ASSIGNED'],
}
const CAN_ASSIGN = ['PENDING', 'ASSIGNED', 'FAILED']
const CAN_CANCEL = ['PENDING', 'ASSIGNED']
const PAGE_SIZE = 15

const TABLE_COLUMNS = [
  { label: 'Tracking #' },
  { label: 'Order', num: true },
  { label: 'Customer' },
  { label: 'Status' },
  { label: 'Agent / carrier' },
  { label: 'ETA' },
  { label: 'Updated' },
  { label: '', width: 140 },
]

// The statuses a shipment may move to from its current status.
function nextStatuses(shipment) {
  return NEXT_STATUSES[shipment.status] || []
}

// Text of an order in the "Order" suggestions, for example "#12 · customer · shipped".
function orderOptionLabel(order) {
  const shippedNote = order.status === 'SHIPPED' ? ' · shipped' : ''
  return `#${order.id} · ${order.customerid || ''}${shippedNote}`
}

// POST body for a new shipment; an empty optional field is sent as null.
function buildShipmentBody(form) {
  return {
    orderId: Number(form.orderId),
    customerId: form.customerId.trim() || null,
    carrier: form.carrier.trim() || null,
    originWarehouseCode: form.originWarehouseCode || null,
    destinationAddress: form.destinationAddress.trim() || null,
    estimatedDeliveryDate: form.estimatedDeliveryDate || null,
  }
}

// PUT body for assigning a delivery agent; the carrier is optional.
function buildAssignBody(form) {
  return {
    deliveryAgentId: form.deliveryAgentId.trim(),
    carrier: form.carrier.trim() || null,
  }
}

// PUT body for a status update; location and description are optional.
function buildStatusBody(form) {
  return {
    status: form.status,
    location: form.location.trim() || null,
    description: form.description.trim() || null,
  }
}

// Details of one shipment: key facts, the destination and the tracking timeline.
function ShipmentDetail({ shipment }) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div className="kpi-inline">
        <KV label="Status"><StatusBadge status={shipment.status} /></KV>
        <KV label="Order">#{shipment.orderId}</KV>
        <KV label="Customer">{shipment.customerId || '—'}</KV>
        <KV label="Carrier">{shipment.carrier || '—'}</KV>
        <KV label="Agent">{shipment.deliveryAgentId || '—'}</KV>
      </div>
      <div className="kpi-inline">
        <KV label="Origin">{shipment.originWarehouseCode || '—'}</KV>
        <KV label="Estimated delivery">{dt(shipment.estimatedDeliveryDate)}</KV>
        <KV label="Dispatched">{dtTime(shipment.dispatchedAt)}</KV>
        <KV label="Delivered">{dtTime(shipment.deliveredAt)}</KV>
      </div>
      {shipment.destinationAddress && (
        <div className="row faint" style={{ fontSize: 13, alignItems: 'flex-start' }}>
          <MapPin size={15} style={{ marginTop: 2 }} />
          <span style={{ color: 'var(--text)' }}>{shipment.destinationAddress}</span>
        </div>
      )}
      <div>
        <SectionLabel>Tracking timeline</SectionLabel>
        <Timeline events={shipment.trackingEvents} />
      </div>
    </div>
  )
}

export default function Shipments() {
  const toast = useToast()
  const { can } = useAuth()
  const isLogistics = can(AUTHZ.LOGISTICS)
  const isDispatcher = can(AUTHZ.WAREHOUSE) // create / assign / cancel: dispatchers only
  const canUpdate = can(AUTHZ.DELIVERY)

  const [statusFilter, setStatusFilter] = useState('')
  const [page, setPage] = useState(0)
  // Shipment shown in the detail dialog (null when closed).
  const [viewedShipment, setViewedShipment] = useState(null)
  const [trackingInput, setTrackingInput] = useState('')
  // Shipment found with "Track by number" (null when nothing is shown).
  const [trackedShipment, setTrackedShipment] = useState(null)
  const [isTracking, setIsTracking] = useState(false)
  // Form of the "New shipment" dialog (null when closed).
  const [newShipment, setNewShipment] = useState(null)
  const [orders, setOrders] = useState([])
  const [warehouses, setWarehouses] = useState([])
  // "Assign agent" dialog: null when closed, otherwise { shipment, deliveryAgentId, carrier }.
  const [assignForm, setAssignForm] = useState(null)
  // "Update status" dialog: null when closed, otherwise { shipment, status, location, description }.
  const [statusUpdate, setStatusUpdate] = useState(null)
  const [shipmentToCancel, setShipmentToCancel] = useState(null)
  const [busy, setBusy] = useState(false)

  // Logistics staff see every shipment, customers only their own.
  const loadShipments = () => {
    const query = { status: statusFilter, page, size: PAGE_SIZE }
    if (isLogistics) return ShipmentsApi.list(query)
    return ShipmentsApi.mine(query)
  }
  const { data, loading, error, reload } = useLoader(
    loadShipments,
    [statusFilter, page, isLogistics],
    { onError: (loadError) => toast.error('Failed to load shipments', errMsg(loadError)) },
  )

  useClampPage(data, page, setPage)

  const track = async (event) => {
    event?.preventDefault()
    const trackingNumber = trackingInput.trim()
    if (!trackingNumber) return
    setIsTracking(true)
    try {
      setTrackedShipment(await ShipmentsApi.track(trackingNumber))
    } catch (trackError) {
      setTrackedShipment(null)
      if (isNotFound(trackError)) {
        toast.error('Tracking number not found', trackingNumber)
      } else {
        toast.error('Tracking failed', errMsg(trackError))
      }
    } finally {
      setIsTracking(false)
    }
  }

  // A late detail answer only updates the shipment that is still on screen.
  const showFresh = (shipmentId, freshShipment) => {
    setViewedShipment((current) => (current?.id === shipmentId ? freshShipment : current))
    setTrackedShipment((current) => (current?.id === shipmentId ? freshShipment : current))
  }

  const openView = async (shipment) => {
    setViewedShipment(shipment)
    try {
      showFresh(shipment.id, await ShipmentsApi.get(shipment.id))
    } catch {
      // the copy from the list is fine
    }
  }

  // Runs one change on a shipment (assign, status update, cancel). Returns true when it worked.
  const runAction = async (apiCall, shipment, successTitle) => {
    setBusy(true)
    try {
      const response = await apiCall()
      toast.success(successTitle, msgOf(response, shipment.trackingNumber))
      reload()
      // Changes answer { message, shipment }; if the shipment is not in the answer, fetch it.
      const answered = response?.shipment ?? response
      let freshShipment
      if (answered?.id === shipment.id) {
        freshShipment = answered
      } else {
        freshShipment = await ShipmentsApi.get(shipment.id).catch(() => null)
      }
      if (freshShipment) showFresh(shipment.id, freshShipment)
      return true
    } catch (actionError) {
      toast.error('Action failed', errMsg(actionError))
      return false
    } finally {
      setBusy(false)
    }
  }

  // ---------- create ----------
  const openCreate = async () => {
    setNewShipment({
      orderId: '',
      customerId: '',
      carrier: '',
      originWarehouseCode: '',
      destinationAddress: '',
      estimatedDeliveryDate: isoDate(3),
    })
    // SHIPPED orders are offered too: an order whose shipment was cancelled can get a new one.
    const [confirmedResult, shippedResult, warehousesResult] = await Promise.allSettled([
      OrdersApi.byStatus('CONFIRMED'),
      OrdersApi.byStatus('SHIPPED'),
      WarehousesApi.list(true),
    ])
    const confirmedOrders = confirmedResult.status === 'fulfilled' ? confirmedResult.value : []
    const shippedOrders = shippedResult.status === 'fulfilled' ? shippedResult.value : []
    setOrders([...confirmedOrders, ...shippedOrders])
    setWarehouses(warehousesResult.status === 'fulfilled' ? warehousesResult.value : [])
  }

  // Choosing an order also fills in its customer and shipping address.
  const pickOrder = (orderId) => {
    const order = orders.find((item) => String(item.id) === String(orderId))
    setNewShipment((current) => ({
      ...current,
      orderId,
      customerId: order?.customerid || current.customerId,
      destinationAddress: order?.shippingAddress || current.destinationAddress,
    }))
  }

  const updateNewShipment = (changes) => setNewShipment({ ...newShipment, ...changes })

  const saveNewShipment = async () => {
    if (!Number(newShipment.orderId)) {
      toast.error('Order ID is required')
      return
    }
    const body = buildShipmentBody(newShipment)

    setBusy(true)
    try {
      const response = await ShipmentsApi.create(body)
      // The answer is { message, shipment } or the shipment itself.
      const created = response?.shipment ?? response
      toast.success('Shipment created', created?.trackingNumber || msgOf(response))
      setNewShipment(null)
      reload()
    } catch (createError) {
      toast.error('Could not create shipment', errMsg(createError))
    } finally {
      setBusy(false)
    }
  }

  // ---------- assign agent ----------
  const openAssign = (shipment) => {
    setAssignForm({
      shipment,
      deliveryAgentId: shipment.deliveryAgentId || '',
      carrier: shipment.carrier || '',
    })
  }

  const saveAssign = async () => {
    if (!assignForm.deliveryAgentId.trim()) {
      toast.error('Delivery agent username is required')
      return
    }
    const assigned = await runAction(
      () => ShipmentsApi.assign(assignForm.shipment.id, buildAssignBody(assignForm)),
      assignForm.shipment,
      'Agent assigned',
    )
    if (assigned) setAssignForm(null)
  }

  // ---------- status update ----------
  const openUpdate = (shipment) => {
    // The first status the shipment may move to is preselected.
    setStatusUpdate({ shipment, status: nextStatuses(shipment)[0] || '', location: '', description: '' })
  }

  const saveUpdate = async () => {
    if (!statusUpdate.status) {
      toast.error('Choose the new status')
      return
    }
    const updated = await runAction(
      () => ShipmentsApi.updateStatus(statusUpdate.shipment.id, buildStatusBody(statusUpdate)),
      statusUpdate.shipment,
      `Shipment ${humanize(statusUpdate.status).toLowerCase()}`,
    )
    if (updated) setStatusUpdate(null)
  }

  const cancelShipment = async () => {
    const cancelled = await runAction(
      () => ShipmentsApi.cancel(shipmentToCancel.id),
      shipmentToCancel,
      'Shipment cancelled',
    )
    if (cancelled) setShipmentToCancel(null)
  }

  // The buttons for what the user may do with a shipment in its current status.
  // compact = icon buttons for a table row; otherwise normal buttons.
  const renderActions = (shipment, compact) => {
    const actions = []
    if (isDispatcher && CAN_ASSIGN.includes(shipment.status)) {
      actions.push({
        icon: UserPlus,
        title: shipment.deliveryAgentId ? 'Reassign agent' : 'Assign agent',
        onClick: () => openAssign(shipment),
      })
    }
    if (canUpdate && nextStatuses(shipment).length > 0) {
      actions.push({
        icon: Navigation,
        title: 'Update status',
        onClick: () => openUpdate(shipment),
        variant: 'primary',
      })
    }
    // A shipment that was ever dispatched (DISPATCHED -> FAILED -> ASSIGNED) cannot be cancelled:
    // its order is SHIPPED.
    if (isDispatcher && CAN_CANCEL.includes(shipment.status) && !shipment.dispatchedAt) {
      actions.push({
        icon: XCircle,
        title: 'Cancel shipment',
        onClick: () => setShipmentToCancel(shipment),
      })
    }

    return actions.map((action) => {
      const Icon = action.icon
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
            <Icon size={15} />
          </Button>
        )
      }
      return (
        <Button
          key={action.title}
          variant={action.variant}
          icon={Icon}
          onClick={action.onClick}
          disabled={busy}
        >
          {action.title}
        </Button>
      )
    })
  }

  // Loading, error, empty list or the table itself.
  const renderTable = () => {
    if (loading && (!data || error)) return <Loading label="Loading shipments…" />
    if (error) return <LoadError error={error} onRetry={reload} what="shipments" />
    if (!data?.items.length) {
      return (
        <EmptyState
          icon={Route}
          title="No shipments"
          message={statusFilter
            ? 'No shipments with this status.'
            : 'Shipments are created automatically when orders are confirmed.'}
        />
      )
    }
    return (
      <>
        <Table columns={TABLE_COLUMNS}>
          {data.items.map((shipment) => (
            <tr key={shipment.id}>
              <td>
                <div className="cell-strong mono">{shipment.trackingNumber}</div>
                <div className="cell-sub">{shipment.originWarehouseCode || ''}</div>
              </td>
              <td className="num mono">#{shipment.orderId}</td>
              <td>{shipment.customerId || <span className="faint">—</span>}</td>
              <td><StatusBadge status={shipment.status} /></td>
              <td style={{ fontSize: 12.5 }}>
                {shipment.deliveryAgentId || <span className="faint">unassigned</span>}
                {shipment.carrier && <div className="cell-sub">{shipment.carrier}</div>}
              </td>
              <td className="faint" style={{ fontSize: 12.5 }}>{dt(shipment.estimatedDeliveryDate)}</td>
              <td className="faint" style={{ fontSize: 12.5 }}>
                {dtTime(shipment.updatedAt || shipment.createdAt)}
              </td>
              <td>
                <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
                  {renderActions(shipment, true)}
                  <Button
                    variant="ghost"
                    size="sm"
                    className="btn-icon"
                    title="Details & tracking"
                    onClick={() => openView(shipment)}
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

  // Text under the page title.
  let summaryText
  if (data) {
    summaryText = `${data.totalElements} shipments`
  } else if (isLogistics) {
    summaryText = 'Shipments'
  } else {
    summaryText = 'Your deliveries and their tracking'
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>{isLogistics ? 'Shipments' : 'My shipments'}</h2>
          <p>{summaryText}</p>
        </div>
        {isLogistics && (
          <div className="row">
            <Button icon={RefreshCw} onClick={reload} disabled={loading}>Refresh</Button>
            {isDispatcher && <Button variant="primary" icon={Plus} onClick={openCreate}>New shipment</Button>}
          </div>
        )}
      </div>

      <Card title="Track by number" style={{ marginBottom: 16 }}>
        <form className="track-box" onSubmit={track}>
          <Input
            placeholder="Tracking number, e.g. SHP-…"
            value={trackingInput}
            onChange={(event) => setTrackingInput(event.target.value)}
          />
          <Button type="submit" variant="primary" icon={Search} disabled={isTracking || !trackingInput.trim()}>
            {isTracking ? 'Searching…' : 'Track'}
          </Button>
          {trackedShipment && <Button onClick={() => setTrackedShipment(null)}>Clear</Button>}
        </form>
        {trackedShipment && (
          <div style={{ marginTop: 18 }}>
            <div
              className="row"
              style={{ justifyContent: 'space-between', marginBottom: 12, flexWrap: 'wrap' }}
            >
              <strong className="mono">{trackedShipment.trackingNumber}</strong>
              <div className="row" style={{ gap: 6 }}>{renderActions(trackedShipment, false)}</div>
            </div>
            <ShipmentDetail shipment={trackedShipment} />
          </div>
        )}
        {!trackedShipment && !isLogistics && (
          <p className="faint" style={{ fontSize: 12.5, margin: '12px 0 0' }}>
            Your shipments are listed below; tracking numbers are also shown on each order under My orders.
          </p>
        )}
      </Card>

      <>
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
            {STATUSES.map((status) => <option key={status} value={status}>{humanize(status)}</option>)}
          </Select>
        </div>
        <Card noBody>
          {renderTable()}
        </Card>
      </>

      <Modal
        open={!!viewedShipment}
        onClose={() => setViewedShipment(null)}
        size="lg"
        title={viewedShipment ? `Shipment ${viewedShipment.trackingNumber}` : ''}
        footer={viewedShipment && (
          <>
            <Button onClick={() => setViewedShipment(null)}>Close</Button>
            <div className="spacer" />
            {renderActions(viewedShipment, false)}
          </>
        )}
      >
        {viewedShipment && <ShipmentDetail shipment={viewedShipment} />}
      </Modal>

      {/* Create */}
      <Modal
        open={!!newShipment}
        onClose={() => setNewShipment(null)}
        size="lg"
        title="New shipment"
        footer={(
          <>
            <Button onClick={() => setNewShipment(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" icon={PackageSearch} onClick={saveNewShipment} disabled={busy}>
              {busy ? 'Saving…' : 'Create shipment'}
            </Button>
          </>
        )}
      >
        {newShipment && (
          <div className="form-grid">
            <Field label="Order" hint="confirmed (and shipped, for a replacement shipment) orders listed">
              <Input
                list="ship-orders"
                type="number"
                min="1"
                placeholder="Order ID"
                value={newShipment.orderId}
                onChange={(event) => pickOrder(event.target.value)}
              />
              <datalist id="ship-orders">
                {orders.map((order) => (
                  <option key={order.id} value={order.id}>{orderOptionLabel(order)}</option>
                ))}
              </datalist>
            </Field>
            <Field label="Customer username" hint="from the order">
              <Input value={newShipment.customerId} readOnly />
            </Field>
            <Field label="Carrier">
              <Input
                placeholder="In-house, BlueDart…"
                value={newShipment.carrier}
                onChange={(event) => updateNewShipment({ carrier: event.target.value })}
              />
            </Field>
            <Field label="Origin warehouse">
              <Select
                value={newShipment.originWarehouseCode}
                onChange={(event) => updateNewShipment({ originWarehouseCode: event.target.value })}
              >
                <option value="">— none —</option>
                {warehouses.map((warehouse) => (
                  <option key={warehouse.id} value={warehouse.code}>
                    {warehouse.code} — {warehouse.name}
                  </option>
                ))}
              </Select>
            </Field>
            <Field label="Destination address" hint="the order's shipping address" full>
              <Textarea value={newShipment.destinationAddress} readOnly />
            </Field>
            <Field label="Estimated delivery">
              <Input
                type="date"
                min={isoDate(0)}
                value={newShipment.estimatedDeliveryDate}
                onChange={(event) => updateNewShipment({ estimatedDeliveryDate: event.target.value })}
              />
            </Field>
          </div>
        )}
        <p className="faint" style={{ fontSize: 12, margin: 0 }}>
          An order can only have one active shipment.
        </p>
      </Modal>

      {/* Assign */}
      <Modal
        open={!!assignForm}
        onClose={() => setAssignForm(null)}
        title={assignForm ? `Assign agent · ${assignForm.shipment.trackingNumber}` : ''}
        footer={(
          <>
            <Button onClick={() => setAssignForm(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" icon={UserPlus} onClick={saveAssign} disabled={busy}>
              {busy ? 'Saving…' : 'Assign'}
            </Button>
          </>
        )}
      >
        {assignForm && (
          <div className="form-grid">
            <Field label="Delivery agent username">
              <Input
                autoFocus
                placeholder="delivery"
                value={assignForm.deliveryAgentId}
                onChange={(event) => setAssignForm({ ...assignForm, deliveryAgentId: event.target.value })}
              />
            </Field>
            <Field label="Carrier" hint="optional">
              <Input
                value={assignForm.carrier}
                onChange={(event) => setAssignForm({ ...assignForm, carrier: event.target.value })}
              />
            </Field>
          </div>
        )}
      </Modal>

      {/* Status update */}
      <Modal
        open={!!statusUpdate}
        onClose={() => setStatusUpdate(null)}
        title={statusUpdate ? `Update status · ${statusUpdate.shipment.trackingNumber}` : ''}
        footer={(
          <>
            <Button onClick={() => setStatusUpdate(null)} disabled={busy}>Cancel</Button>
            <Button variant="primary" icon={Navigation} onClick={saveUpdate} disabled={busy}>
              {busy ? 'Saving…' : 'Update'}
            </Button>
          </>
        )}
      >
        {statusUpdate && (
          <div className="form-grid">
            <Field label="Current">
              <div style={{ paddingTop: 6 }}><StatusBadge status={statusUpdate.shipment.status} /></div>
            </Field>
            <Field label="New status">
              <Select
                value={statusUpdate.status}
                onChange={(event) => setStatusUpdate({ ...statusUpdate, status: event.target.value })}
              >
                {nextStatuses(statusUpdate.shipment).map((status) => (
                  <option key={status} value={status}>{humanize(status)}</option>
                ))}
              </Select>
            </Field>
            <Field label="Location" full>
              <Input
                placeholder="Hub / city"
                value={statusUpdate.location}
                onChange={(event) => setStatusUpdate({ ...statusUpdate, location: event.target.value })}
              />
            </Field>
            <Field label="Description" full>
              <Textarea
                placeholder={statusUpdate.status === 'FAILED'
                  ? 'Reason, e.g. customer not available'
                  : 'Optional note'}
                value={statusUpdate.description}
                onChange={(event) => setStatusUpdate({ ...statusUpdate, description: event.target.value })}
              />
            </Field>
          </div>
        )}
      </Modal>

      <ConfirmDialog
        open={!!shipmentToCancel}
        onClose={() => setShipmentToCancel(null)}
        busy={busy}
        confirmText="Cancel shipment"
        onConfirm={cancelShipment}
        title="Cancel shipment"
        message={
          `Cancel shipment ${shipmentToCancel?.trackingNumber}? Only shipments that have never been `
          + 'dispatched, for orders that are not yet shipped, can be cancelled.'
        }
      />
    </>
  )
}
