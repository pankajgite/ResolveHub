import axios from 'axios'

const client = axios.create({ baseURL: '/api/v1/auth/staff/', timeout: 30000 })

async function post(path, body, expected) {
  const { data } = await client.post(path, body)
  if (data?.code !== expected) throw new Error('Unexpected response')
  return data
}

export const registration = {
  async register(values) {
    const { registrationId } = await post('register', values, 'VERIFICATION_PENDING')
    if (!/^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/i.test(registrationId)) {
      throw new Error('Missing registration ID')
    }
    return registrationId
  },
  verify: (registrationId, code) => post('verify-email', { registrationId, code }, 'EMAIL_VERIFIED'),
  resend: registrationId => post('resend-verification', { registrationId }, 'RESEND_ACCEPTED'),
}

export function messageFor(error) {
  switch (error.response?.data?.code) {
    case 'REGISTRATION_CONFLICT': return 'That organization slug or administrator email is already in use.'
    case 'INVALID_OR_EXPIRED_CODE': return 'This code is invalid or expired. Check your latest email or request a new code.'
    case 'INVALID_REQUEST': return 'Check your details and try again.'
    default: return 'We couldn’t complete your request. Check your connection and try again.'
  }
}
