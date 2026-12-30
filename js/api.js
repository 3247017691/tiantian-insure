import { ApiError, statusMessage, toApiError } from './engine/errors.js'
import { OfflineEngine } from './engine/offline.js'

/** Keep parity with the historic detection rule: gateway on localhost:8180 is live. */
export function isLiveHost() {
  return (
    ['127.0.0.1', 'localhost'].includes(location.hostname) &&
    location.port === '8180'
  )
}

async function liveRequest(visitor, path, options = {}) {
  const { method = 'GET', body, headers = {}, idempotencyKey, adminToken } = options
  const requestHeaders = {
    'X-Visitor': visitor,
    ...headers,
  }
  if (body !== undefined) requestHeaders['Content-Type'] = 'application/json'
  if (idempotencyKey) requestHeaders['Idempotency-Key'] = idempotencyKey
  if (adminToken !== undefined) requestHeaders['X-Admin'] = adminToken
  let response
  try {
    response = await fetch(`/api/${path}`, {
      method,
      headers: requestHeaders,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
  } catch (networkError) {
    throw new ApiError(0, 'NETWORK_ERROR', '服务暂不可用，请检查本地服务是否已启动。')
  }
  const raw = await response.text()
  let payload = null
  if (raw) {
    try {
      payload = JSON.parse(raw)
    } catch {
      payload = { message: raw }
    }
  }
  if (!response.ok) {
    throw toApiError(
      response.status,
      payload,
      statusMessage(response.status)
    )
  }
  return payload
}

function createLiveClient(visitor) {
  return {
    live: true,
    visitor,
    mode: () => liveRequest(visitor, 'mode'),
    listProducts: () => liveRequest(visitor, 'products'),
    getProduct: (id) => liveRequest(visitor, `products/${encodeURIComponent(id)}`),
    quote: (body) => liveRequest(visitor, 'quote', { method: 'POST', body }),
    submitOrder: (body, idempotencyKey) =>
      liveRequest(visitor, 'orders', {
        method: 'POST',
        body,
        idempotencyKey,
      }),
    listOrders: () => liveRequest(visitor, 'orders'),
    simulatePay: (orderId) =>
      liveRequest(visitor, `orders/${encodeURIComponent(orderId)}/simulate`, {
        method: 'POST',
        body: {},
      }),
    sandboxPay: (orderId) =>
      liveRequest(visitor, `orders/${encodeURIComponent(orderId)}/sandbox`, {
        method: 'POST',
        body: {},
      }),
    adminListOrders: (state, adminToken) => {
      const query = state ? `?state=${encodeURIComponent(state)}` : ''
      return liveRequest(visitor, `admin/orders${query}`, { adminToken })
    },
    adminApproveOrder: (orderId, adminToken) =>
      liveRequest(
        visitor,
        `admin/orders/${encodeURIComponent(orderId)}/approve`,
        { method: 'POST', body: {}, adminToken }
      ),
    adminRejectOrder: (orderId, adminToken) =>
      liveRequest(
        visitor,
        `admin/orders/${encodeURIComponent(orderId)}/reject`,
        { method: 'POST', body: {}, adminToken }
      ),
    adminUpdateRate: (planId, rate, adminToken) =>
      liveRequest(
        visitor,
        `admin/plans/${encodeURIComponent(planId)}/rate`,
        { method: 'PUT', body: { rate }, adminToken }
      ),
    adminUpsertFactor: (planId, dimension, value, multiplier, adminToken) =>
      liveRequest(
        visitor,
        `admin/plans/${encodeURIComponent(planId)}/factors/${encodeURIComponent(
          dimension
        )}/${encodeURIComponent(value)}`,
        { method: 'PUT', body: { multiplier }, adminToken }
      ),
    adminUpdatePlan: (planId, body, adminToken) =>
      liveRequest(visitor, `admin/plans/${encodeURIComponent(planId)}`, {
        method: 'PUT',
        body,
        adminToken,
      }),
    adminSetPlanEnabled: (planId, enabled, adminToken) =>
      liveRequest(
        visitor,
        `admin/plans/${encodeURIComponent(planId)}/enabled`,
        { method: 'PUT', body: { enabled }, adminToken }
      ),
    chat: (text) => liveRequest(visitor, 'chat', { method: 'POST', body: { text } }),
    event: (event) =>
      liveRequest(visitor, 'events', { method: 'POST', body: event }),
    metrics: () => liveRequest(visitor, 'metrics'),
  }
}

function createOfflineClient(visitor) {
  const engine = new OfflineEngine(visitor)
  const call =
    (method) =>
    async (...args) =>
      engine[method](...args)
  return {
    live: false,
    visitor,
    engine,
    mode: call('mode'),
    listProducts: call('listProducts'),
    getProduct: call('getProduct'),
    quote: call('quote'),
    submitOrder: call('submitOrder'),
    listOrders: call('listOrders'),
    simulatePay: call('simulatePay'),
    sandboxPay: call('sandboxPay'),
    adminListOrders: call('adminListOrders'),
    adminApproveOrder: call('adminApproveOrder'),
    adminRejectOrder: call('adminRejectOrder'),
    adminUpdateRate: call('adminUpdateRate'),
    adminUpsertFactor: call('adminUpsertFactor'),
    adminUpdatePlan: call('adminUpdatePlan'),
    adminSetPlanEnabled: call('adminSetPlanEnabled'),
    adminKnownPlans: call('adminKnownPlans'),
    adminCreateDemoReviewOrder: call('adminCreateDemoReviewOrder'),
    chat: call('chat'),
    event: call('event'),
    metrics: call('metrics'),
  }
}

export function createClient(visitor) {
  return isLiveHost() ? createLiveClient(visitor) : createOfflineClient(visitor)
}
