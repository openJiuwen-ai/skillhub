export function unwrapResult(response) {
  const body = response.data
  if (!body || typeof body !== 'object' || typeof body.code !== 'number' || !('traceId' in body && 'data' in body)) return body
  if (body.code === 200) return body.data

  const error = new Error(body.message || '请求处理失败')
  error.response = response
  throw error
}
