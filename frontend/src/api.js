const TOKEN_KEY = 'smart_triage_token'
const USER_KEY = 'smart_triage_user'

export function getToken() {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function getSavedUser() {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || 'null')
  } catch {
    return null
  }
}

export function saveAuth(data) {
  localStorage.setItem(TOKEN_KEY, data.token)
  localStorage.setItem(USER_KEY, JSON.stringify({ userId: data.userId, role: data.role }))
}

export function clearAuth() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(USER_KEY)
}

async function request(url, options = {}) {
  const token = getToken()
  const headers = {
    'Content-Type': 'application/json',
    ...(options.headers || {})
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }

  const res = await fetch(url, { ...options, headers })
  if (res.status === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent('smart-triage:unauthorized'))
    throw new Error('登录状态已过期，请重新登录')
  }
  const json = await res.json()
  if (json.code === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent('smart-triage:unauthorized'))
    throw new Error(json.message || '登录状态已过期，请重新登录')
  }
  if (json.code !== 200) {
    throw new Error(json.message || '请求失败')
  }
  return json.data
}

export const api = {
  login: (account, password = '') =>
    request('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ account, phone: account, password })
    }),

  register: (phone, password) =>
    request('/api/auth/register', {
      method: 'POST',
      body: JSON.stringify({ phone, password })
    }),

  getDepartments: () => request('/api/departments'),
  getDoctors: () => request('/api/schedules/doctors'),
  getSchedules: (deptId, onlyAvailable = false) => {
    const params = new URLSearchParams()
    if (deptId) params.set('deptId', deptId)
    if (onlyAvailable) params.set('onlyAvailable', 'true')
    return request(`/api/schedules?${params.toString()}`)
  },

  getPatients: () => request('/api/patients'),
  createPatient: (payload) =>
    request('/api/patients', {
      method: 'POST',
      body: JSON.stringify(payload)
    }),
  updatePatient: (id, payload) =>
    request(`/api/patients/${id}`, {
      method: 'PUT',
      body: JSON.stringify(payload)
    }),
  deletePatient: (id) =>
    request(`/api/patients/${id}`, {
      method: 'DELETE'
    }),

  getAppointments: () => request('/api/appointments'),
  createAppointment: (patientId, scheduleId) =>
    request('/api/appointments', {
      method: 'POST',
      body: JSON.stringify({ patientId, scheduleId })
    }),
  payAppointment: (orderNo) =>
    request(`/api/appointments/${orderNo}/pay`, { method: 'POST' }),
  cancelAppointment: (orderNo) =>
    request(`/api/appointments/${orderNo}/cancel`, { method: 'POST' }),

  getQueueProgress: (scheduleId, myQueueNo, orderNo = '') =>
    request(`/api/queues/${scheduleId}?myQueueNo=${myQueueNo}&orderNo=${encodeURIComponent(orderNo)}`),

  checkInQueue: (orderNo) =>
    request(`/api/queues/${orderNo}/checkin`, { method: 'POST' }),

  requeueQueue: (orderNo) =>
    request(`/api/queues/${orderNo}/requeue`, { method: 'POST' }),

  getMedicalRecord: (orderId) => request(`/api/records/${orderId}`),

  getTriageRecommend: (sessionId) => request(`/api/triage/session/${sessionId}/recommend`),

  explainRecord: (orderId) => request(`/api/triage/explain-record/${orderId}`),

  async fetchRecordPdfUrl(orderId) {
    const token = getToken()
    const res = await fetch(`/api/records/${orderId}/pdf`, {
      headers: token ? { Authorization: `Bearer ${token}` } : {}
    })
    if (!res.ok) {
      throw new Error('暂无电子病历或无权打印')
    }
    const contentType = res.headers.get('content-type') || ''
    if (contentType.includes('application/json')) {
      const json = await res.json()
      throw new Error(json.message || '获取电子病历失败')
    }
    const blob = await res.blob()
    return URL.createObjectURL(blob)
  },

  async streamTriageChat(sessionId, message, onChunk) {
    const token = getToken()
    const res = await fetch('/api/triage/chat', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {})
      },
      body: JSON.stringify({ sessionId, message })
    })
    if (!res.ok || !res.body) {
      if (res.status === 401) {
        clearAuth()
        window.dispatchEvent(new CustomEvent('smart-triage:unauthorized'))
        throw new Error('登录状态已过期，请重新登录后使用 AI 导诊')
      }
      if (res.status === 429) {
        throw new Error('提问过于频繁，请稍后再试')
      }
      let errMsg = `AI 导诊服务暂不可用（HTTP ${res.status}）`
      try {
        const errJson = await res.json()
        if (errJson?.message) errMsg = errJson.message
      } catch {
        // ignore non-JSON error body
      }
      throw new Error(errMsg)
    }

    const reader = res.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''

    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      const lines = buffer.split('\n')
      buffer = lines.pop() || ''
      for (const line of lines) {
        if (line.startsWith('data:')) {
          onChunk(line.slice(5))
        }
      }
    }
    if (buffer.startsWith('data:')) {
      onChunk(buffer.slice(5))
    }
  }
}
