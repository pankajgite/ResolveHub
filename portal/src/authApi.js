import axios from 'axios'

const options = { baseURL: '/api/v1/auth/staff/', timeout: 20000, withCredentials: true }
// Cookie operations never run the bearer retry interceptor.
const cookies = axios.create(options)
const protectedApi = axios.create(options)
let access = null
let inFlight
let generation = 0
const listeners = new Set()
const channel = typeof BroadcastChannel === 'function' ? new BroadcastChannel('resolvehub-session') : null

function clear() {
  generation++
  access = null
  listeners.forEach(notify => notify(null))
}

if (channel) channel.onmessage = clear

export function observeSession(notify) {
  listeners.add(notify)
  return () => listeners.delete(notify)
}

// Serialize mutations to the shared cookie across tabs where Web Locks is available.
function exclusive(operation) {
  return navigator.locks ? navigator.locks.request('resolvehub-cookie', operation) : operation()
}

async function mutate(path, body = {}) {
  const { data: csrf } = await cookies.get('csrf')
  const { data } = await cookies.post(path, body, { headers: { [csrf.headerName]: csrf.token } })
  return data
}

function accept(data) {
  if (!data?.accessToken || !data.user?.staffId) throw new Error('Incomplete authentication response')
  access = data.accessToken
  listeners.forEach(notify => notify(data.user))
  return data.user
}

export function login(values) {
  return exclusive(async () => {
    const data = await mutate('login', values)
    generation++
    channel?.postMessage('changed')
    return accept(data)
  })
}

export function logout() {
  return exclusive(async () => {
    await mutate('logout')
    clear()
    channel?.postMessage('logout')
  })
}

function refresh() {
  if (!inFlight) {
    const before = generation
    inFlight = exclusive(async () => {
      if (generation !== before) throw new Error('Session changed')
      const data = await mutate('refresh')
      if (generation !== before) throw new Error('Session changed')
      accept(data)
    }).catch(error => {
      if (generation === before) clear()
      throw error
    }).finally(() => { inFlight = null })
  }
  return inFlight
}

protectedApi.interceptors.request.use(config => {
  config.sessionGeneration = generation
  if (access) config.headers.Authorization = 'Bearer ' + access
  return config
})

protectedApi.interceptors.response.use(response => response, async error => {
  const config = error.config
  if (error.response?.status !== 401 || !config || config.sessionGeneration !== generation) throw error
  if (config.method !== 'get' && config.url?.startsWith('applications')) {
    await refresh()
    throw error // Never replay an application write or a one-time credential response.
  }
  if (config.retried) {
    clear()
    throw error
  }
  config.retried = true
  if (config.headers.Authorization === 'Bearer ' + access) await refresh()
  if (!access || config.sessionGeneration !== generation) throw error
  return protectedApi.request(config)
})

export async function helpdesk(method, path, data, params) {
  const res = await protectedApi.request({baseURL:'/api/v1/helpdesk',method,url:path,data,params})
  if (res.config.sessionGeneration !== generation) throw new Error('Session changed')
  return res.data
}

export async function organization(method, path = '', data, params) {
  const res = await protectedApi.request({ baseURL: '/api/v1/organizations/me', method, url: path, data, params })
    .catch(error => {
      if (error.response?.status === 403 && error.config?.sessionGeneration === generation) {
        window.dispatchEvent(new Event('resolvehub:forbidden'))
      }
      throw error
    })
  if (res.config.sessionGeneration !== generation) throw new Error('Session changed')
  return res.data
}

export async function acceptInvitation(details) {
  const result = await cookies.post('accept-invitation', details)
  if (result.data.code !== 'INVITATION_ACCEPTED') throw new Error('Invalid invitation')
}

export async function currentUser() {
  if (!access) await refresh()
  const { data, config } = await protectedApi.get('me')
  if (config.sessionGeneration !== generation) throw new Error('Session changed')
  return data
}
