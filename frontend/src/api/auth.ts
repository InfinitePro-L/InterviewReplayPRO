import { requestJson } from './http'
import { clearAuth, setStoredUser, setToken, type StoredUser } from '@/utils/authToken'

export interface AuthResponse {
  token: string
  tokenType: string
  expiresInSeconds: number
  user: StoredUser
}

export const authApi = {
  async login(username: string, password: string): Promise<AuthResponse> {
    const data = await requestJson<AuthResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    })
    setToken(data.token)
    setStoredUser(data.user)
    return data
  },

  async register(username: string, password: string, nickname?: string): Promise<AuthResponse> {
    const data = await requestJson<AuthResponse>('/api/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({ username, password, nickname }),
    })
    setToken(data.token)
    setStoredUser(data.user)
    return data
  },

  logout(): void {
    clearAuth()
  },
}
