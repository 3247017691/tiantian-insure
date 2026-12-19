/** API error carrying the same status/code/message shape as the gateway responses. */
export class ApiError extends Error {
  constructor(status, code, message, details = null) {
    super(message || '请求失败')
    this.name = 'ApiError'
    this.status = status
    this.code = code || 'ERROR'
    this.details = details
  }
}

export function statusMessage(status) {
  if (status === 403) return '管理令牌无效或未启用此功能。'
  if (status === 404) return '资源不存在或已下架。'
  if (status === 409) return '请求冲突：状态或幂等参数已变化。'
  if (status === 422) return '核保结论无法用于当前投保参数。'
  if (status === 400) return '请检查输入参数。'
  if (status === 503) return '核保服务暂不可用，请稍后重试。'
  return '服务暂不可用，请检查本地服务。'
}

export function toApiError(status, payload, fallback) {
  const message =
    (payload && (payload.message || payload.error)) ||
    fallback ||
    statusMessage(status)
  const code = (payload && payload.code) || `HTTP_${status}`
  return new ApiError(status, code, message, payload)
}
