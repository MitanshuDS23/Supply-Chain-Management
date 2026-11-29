import { useEffect, useState } from 'react'
import {
  Sparkles, RefreshCw, TrendingUp, AlertTriangle, CheckCircle2, AlertOctagon, ClipboardList, Flame, BellRing,
} from 'lucide-react'
import {
  Recommendations as RecommendationsApi, Inventory as InventoryApi, PurchaseOrders as PurchaseOrdersApi,
  errMsg, msgOf,
} from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ } from '../auth/roles.js'
import {
  Button, Card, Table, Loading, EmptyState, LoadError, Badge, StatusBadge, Stat, num, dtTime, humanize,
} from '../components/ui.jsx'

const DEFAULT_PERCENT = 20
const URGENCY_ORDER = { CRITICAL: 0, HIGH: 1, MEDIUM: 2 }

// Sort helper: most urgent first; unknown urgency levels go last.
function byUrgency(a, b) {
  const rankA = URGENCY_ORDER[a.urgencyLevel] ?? 9
  const rankB = URGENCY_ORDER[b.urgencyLevel] ?? 9
  return rankA - rankB
}

// Time of a stock alert: when it happened, else when it was received.
function eventTime(event) {
  return new Date(event.timestamp || event.receivedAt || 0)
}

// "Days left" text: ∞ when the value is missing or 999 and more.
function daysLeftText(days) {
  if (days == null || days >= 999) return '∞'
  return num(days)
}

// POST body for a draft purchase order with the recommended quantity of one product.
function buildPurchaseOrderBody(recommendation) {
  return {
    supplierId: recommendation.supplierId,
    notes: `Raised from ${humanize(recommendation.urgencyLevel)} restock recommendation`,
    items: [{ productId: recommendation.productId, quantity: recommendation.recommendedQuantity }],
  }
}

export default function Recommendations() {
  const toast = useToast()
  const { can } = useAuth()
  const canRestock = can(AUTHZ.INVENTORY_WRITE)
  const canRaisePO = can(AUTHZ.PROCUREMENT)

  const [recommendations, setRecommendations] = useState([])
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState(null)
  // Threshold shown on the slider, and the threshold the list was last loaded with.
  const [sliderPercent, setSliderPercent] = useState(DEFAULT_PERCENT)
  const [appliedPercent, setAppliedPercent] = useState(DEFAULT_PERCENT)
  const [summary, setSummary] = useState(null)
  const [topProducts, setTopProducts] = useState(null)
  const [stockEvents, setStockEvents] = useState(null)
  // Product id of the row a restock or purchase order is running for.
  const [busyProductId, setBusyProductId] = useState(null)

  const loadList = async (percent = appliedPercent) => {
    setLoading(true)
    setLoadError(null)
    try {
      let list
      if (percent === DEFAULT_PERCENT) {
        list = await RecommendationsApi.all()
      } else {
        list = await RecommendationsApi.threshold(percent)
      }
      setRecommendations([...list].sort(byUrgency))
      setAppliedPercent(percent)
    } catch (error) {
      setLoadError(error)
      toast.error('Failed to load recommendations', errMsg(error))
    } finally {
      setLoading(false)
    }
  }

  // Summary numbers, top products and recent alerts. A part that fails to load is shown as empty.
  const loadSidePanels = async () => {
    const [summaryResult, topResult, eventsResult] = await Promise.allSettled([
      RecommendationsApi.summary(),
      RecommendationsApi.topProducts(10),
      RecommendationsApi.events(),
    ])
    setSummary(summaryResult.status === 'fulfilled' ? summaryResult.value : null)
    setTopProducts(topResult.status === 'fulfilled' ? topResult.value : [])
    setStockEvents(eventsResult.status === 'fulfilled' ? eventsResult.value : [])
  }

  const refresh = () => {
    loadList(appliedPercent)
    loadSidePanels()
  }

  useEffect(() => {
    loadList(DEFAULT_PERCENT)
    loadSidePanels()
  }, []) // eslint-disable-line react-hooks/exhaustive-deps

  // Called when the slider is released: reload only if the threshold really changed.
  const applyThreshold = () => {
    if (sliderPercent !== appliedPercent) loadList(sliderPercent)
  }

  const restock = async (recommendation) => {
    const quantity = recommendation.recommendedQuantity
    if (!quantity || quantity <= 0) {
      toast.info('Nothing to restock')
      return
    }
    setBusyProductId(recommendation.productId)
    try {
      const body = { quantity, notes: 'Restock from recommendation' }
      const response = await InventoryApi.restock(recommendation.productId, body)
      toast.success('Restocked', msgOf(response, `${recommendation.productName}: +${quantity}`))
      refresh()
    } catch (error) {
      toast.error('Restock failed', errMsg(error))
    } finally {
      setBusyProductId(null)
    }
  }

  const raisePurchaseOrder = async (recommendation) => {
    if (!recommendation.supplierId) {
      toast.error('No supplier linked to this product')
      return
    }
    setBusyProductId(recommendation.productId)
    try {
      const response = await PurchaseOrdersApi.create(buildPurchaseOrderBody(recommendation))
      // The answer is { message, purchaseOrder } or the purchase order itself.
      const purchaseOrder = response?.purchaseOrder ?? response
      let detail = msgOf(response)
      if (purchaseOrder?.poNumber) {
        detail = `${purchaseOrder.poNumber} for ${recommendation.supplierName || recommendation.supplierId}`
      }
      toast.success('Draft purchase order created', detail)
    } catch (error) {
      toast.error('Could not create purchase order', errMsg(error))
    } finally {
      setBusyProductId(null)
    }
  }

  // Number of suggestions with one urgency level: taken from the summary, else counted from the list.
  const countByUrgency = (level) => {
    const fromSummary = summary?.[level]
    if (fromSummary != null) return fromSummary
    return recommendations.filter((item) => item.urgencyLevel === level.toUpperCase()).length
  }

  // Largest "units ordered" of the top products (at least 1); the bars are drawn relative to it.
  const unitCounts = (topProducts || []).map((product) => product.unitsOrdered || 0)
  const maxUnits = Math.max(1, ...unitCounts)

  const canAct = canRestock || canRaisePO

  // The threshold slider in the head of the suggestions card.
  const renderThresholdSlider = () => (
    <div className="row" style={{ gap: 10 }}>
      <span className="faint" style={{ fontSize: 12.5 }}>Threshold</span>
      <input
        type="range"
        min="5"
        max="100"
        step="5"
        value={sliderPercent}
        onChange={(event) => setSliderPercent(Number(event.target.value))}
        onMouseUp={applyThreshold}
        onTouchEnd={applyThreshold}
        onKeyUp={applyThreshold}
        style={{ width: 120 }}
        aria-label="Threshold percent"
      />
      <Badge tone="primary">{sliderPercent}%</Badge>
    </div>
  )

  const renderRecommendationRow = (recommendation) => {
    const isBusy = busyProductId === recommendation.productId
    return (
      <tr key={recommendation.productId}>
        <td>
          <div className="cell-strong">{recommendation.productName || `#${recommendation.productId}`}</div>
          <div className="cell-sub">#{recommendation.productId}</div>
        </td>
        <td className="num mono">{num(recommendation.currentStock)}</td>
        <td className="num mono">{num(recommendation.reorderLevel)}</td>
        <td className="num mono cell-strong" style={{ color: 'var(--primary)' }}>
          +{num(recommendation.recommendedQuantity)}
        </td>
        <td><StatusBadge status={recommendation.urgencyLevel} /></td>
        <td className="num mono">
          {recommendation.dailySalesRate != null ? Number(recommendation.dailySalesRate).toFixed(1) : '—'}
        </td>
        <td className="num mono">{daysLeftText(recommendation.daysUntilStockout)}</td>
        <td>
          {recommendation.supplierName || recommendation.supplierId || <span className="faint">—</span>}
        </td>
        {canAct && (
          <td>
            <div className="row" style={{ justifyContent: 'flex-end', gap: 4 }}>
              {canRaisePO && recommendation.supplierId && (
                <Button
                  size="sm"
                  icon={ClipboardList}
                  onClick={() => raisePurchaseOrder(recommendation)}
                  disabled={isBusy}
                  title="Create a draft purchase order"
                >
                  PO
                </Button>
              )}
              {canRestock && (
                <Button variant="primary" size="sm" onClick={() => restock(recommendation)} disabled={isBusy}>
                  {isBusy ? '…' : 'Restock'}
                </Button>
              )}
            </div>
          </td>
        )}
      </tr>
    )
  }

  // Loading, error, "all good" or the table of suggestions.
  const renderTable = () => {
    if (loading) return <Loading label="Analyzing stock…" />
    if (loadError) {
      return <LoadError error={loadError} onRetry={() => loadList(appliedPercent)} what="recommendations" />
    }
    if (recommendations.length === 0) {
      return (
        <EmptyState
          icon={CheckCircle2}
          title="All good!"
          message="No products need restocking at this threshold."
        />
      )
    }

    const columns = [
      { label: 'Product' },
      { label: 'Current', num: true },
      { label: 'Reorder', num: true },
      { label: 'Recommend', num: true },
      { label: 'Urgency' },
      { label: 'Sales / day', num: true },
      { label: 'Days left', num: true },
      { label: 'Supplier' },
    ]
    if (canAct) columns.push({ label: '', width: 170 })

    return (
      <Table columns={columns}>
        {recommendations.map(renderRecommendationRow)}
      </Table>
    )
  }

  // Loading, "no sales" or the ranked list of best-selling products.
  const renderTopProducts = () => {
    if (topProducts == null) return <Loading />
    if (topProducts.length === 0) {
      return (
        <EmptyState
          icon={Flame}
          title="No sales yet"
          message="Built from order events as orders are placed."
        />
      )
    }
    return (
      <div className="rank-list">
        {topProducts.map((product, index) => {
          const barWidth = `${((product.unitsOrdered || 0) / maxUnits) * 100}%`
          return (
            <div key={product.productId} className="rank-item">
              <span className="rank">{index + 1}</span>
              <div style={{ flex: 1, minWidth: 0 }}>
                <div className="row" style={{ justifyContent: 'space-between' }}>
                  <span className="cell-strong">{product.productName || `#${product.productId}`}</span>
                  <span className="mono faint" style={{ fontSize: 12.5 }}>
                    {num(product.unitsOrdered)} units
                  </span>
                </div>
                <div className="progress" style={{ marginTop: 5 }}>
                  <span style={{ width: barWidth, background: 'var(--primary)' }} />
                </div>
              </div>
            </div>
          )
        })}
      </div>
    )
  }

  // Loading, "no alerts" or the ten most recent stock alerts.
  const renderStockEvents = () => {
    if (stockEvents == null) return <Loading />
    if (stockEvents.length === 0) {
      return (
        <EmptyState
          icon={BellRing}
          title="No alerts received"
          message="Low-stock and out-of-stock events from inventory appear here."
        />
      )
    }
    const latestEvents = [...stockEvents]
      .sort((a, b) => eventTime(b) - eventTime(a))
      .slice(0, 10)
    return (
      <div className="rank-list">
        {latestEvents.map((event, index) => {
          const when = dtTime(event.timestamp || event.receivedAt)
          return (
            <div
              key={`${event.productId}-${event.timestamp}-${index}`}
              className="rank-item"
              style={{ justifyContent: 'space-between' }}
            >
              <div>
                <div className="cell-strong">{event.productName || `#${event.productId}`}</div>
                <div className="cell-sub">
                  {num(event.quantity)} left · reorder at {num(event.threshold)} · {when}
                </div>
              </div>
              <Badge tone={event.eventType === 'OUT_OF_STOCK' ? 'danger' : 'warning'} dot>
                {humanize(event.eventType)}
              </Badge>
            </div>
          )
        })}
      </div>
    )
  }

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Stock Recommendations</h2>
          <p>Restock suggestions based on stock levels, reorder points and sales rate</p>
        </div>
        <Button icon={RefreshCw} onClick={refresh} disabled={loading}>Refresh</Button>
      </div>

      <div className="stat-grid">
        <Stat
          icon={Sparkles}
          tone="primary"
          label="Total suggestions"
          value={num(summary?.total ?? recommendations.length)}
          foot="Products needing restock"
        />
        <Stat
          icon={AlertOctagon}
          tone="danger"
          label="Critical"
          value={num(countByUrgency('critical'))}
          foot="Out of stock or about to run out"
        />
        <Stat
          icon={AlertTriangle}
          tone="warning"
          label="High"
          value={num(countByUrgency('high'))}
          foot="Well below reorder level"
        />
        <Stat
          icon={TrendingUp}
          tone="info"
          label="Medium"
          value={num(countByUrgency('medium'))}
          foot="Approaching reorder level"
        />
      </div>

      <Card title="Restock suggestions" actions={renderThresholdSlider()} noBody>
        {renderTable()}
      </Card>

      <div className="chart-grid" style={{ marginTop: 16, gridTemplateColumns: '1fr 1fr' }}>
        <Card
          title={(
            <div className="row" style={{ gap: 8 }}>
              <Flame size={16} color="var(--warning)" />
              <h3>Top products</h3>
            </div>
          )}
          noBody
        >
          {renderTopProducts()}
        </Card>

        <Card
          title={(
            <div className="row" style={{ gap: 8 }}>
              <BellRing size={16} color="var(--danger)" />
              <h3>Recent stock alerts</h3>
            </div>
          )}
          noBody
        >
          {renderStockEvents()}
        </Card>
      </div>
    </>
  )
}
