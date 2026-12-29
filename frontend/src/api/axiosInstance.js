import axios from 'axios'

const rawApiOrigin = (import.meta.env.VITE_API_BASE_URL || '').trim().replace(/\/+$/, '')

/**
 * Resolved API base URL:
 *  - Local Vite dev / Nginx / same-origin: '/api'
 *  - Split deployment (Cloudflare Pages -> Heroku): '<VITE_API_BASE_URL>/api'
 */
export const API_BASE_URL = rawApiOrigin
  ? (rawApiOrigin.endsWith('/api') ? rawApiOrigin : `${rawApiOrigin}/api`)
  : '/api'

/**
 * Public Axios client (no 401 refresh loop interceptor) for login, OTP, and token refresh.
 */
export const publicApi = axios.create({
  baseURL: API_BASE_URL,
  headers: { 'Content-Type': 'application/json' },
})

const api = axios.create({
  baseURL: API_BASE_URL,
  headers: { 'Content-Type': 'application/json' },
})

// ── Request interceptor — attach access token ─────────────────
api.interceptors.request.use((config) => {
  const token = localStorage.getItem('accessToken')
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

// ── Response interceptor — token refresh on 401 ───────────────
let isRefreshing = false
let failedQueue = []

const processQueue = (error, token = null) => {
  failedQueue.forEach((prom) => {
    if (error) prom.reject(error)
    else prom.resolve(token)
  })
  failedQueue = []
}

const rejectHtmlFallback = (response) => {
  const contentType = response?.headers?.['content-type'] || ''
  if (
    typeof response?.data === 'string' &&
    (contentType.includes('text/html') || /^\s*<!doctype\s+html/i.test(response.data))
  ) {
    return Promise.reject(new Error('API backend is unreachable (received HTML instead of JSON).'))
  }
  return response
}

publicApi.interceptors.response.use(rejectHtmlFallback)

api.interceptors.response.use(
  rejectHtmlFallback,
  async (error) => {
    const originalRequest = error.config

    // Only refresh on 401 and only once per request
    if (error.response?.status === 401 && !originalRequest._retry) {
      if (isRefreshing) {
        // Queue the request while token is being refreshed
        return new Promise((resolve, reject) => {
          failedQueue.push({ resolve, reject })
        })
          .then((token) => {
            originalRequest.headers.Authorization = `Bearer ${token}`
            return api(originalRequest)
          })
          .catch((err) => Promise.reject(err))
      }

      originalRequest._retry = true
      isRefreshing = true

      const refreshToken = localStorage.getItem('refreshToken')
      if (!refreshToken) {
        // No refresh token — force logout
        localStorage.clear()
        window.location.href = '/login'
        return Promise.reject(error)
      }

      try {
        const { data } = await publicApi.post('/auth/refresh', { refreshToken })
        localStorage.setItem('accessToken', data.accessToken)
        localStorage.setItem('refreshToken', data.refreshToken)

        processQueue(null, data.accessToken)
        originalRequest.headers.Authorization = `Bearer ${data.accessToken}`
        return api(originalRequest)
      } catch (refreshError) {
        processQueue(refreshError, null)
        localStorage.clear()
        window.location.href = '/login'
        return Promise.reject(refreshError)
      } finally {
        isRefreshing = false
      }
    }

    return Promise.reject(error)
  }
)

export default api
