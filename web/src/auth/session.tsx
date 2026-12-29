import { createContext, type ReactNode, use, useCallback, useMemo, useState } from 'react'
import { type Api, createApi } from '../api/endpoints'
import { createRequest, type TokenSource } from '../api/http'
import type { Role } from '../api/types'

export interface Persona {
  role: Role
  name: string
  subject: string
  organisationId: string
  facilityIds: string[]
  carerId?: string
}

interface Session {
  persona?: Persona
  api: Api
  signIn: (persona: Persona) => void
  signOut: () => void
}

const STORAGE_KEY = 'sanitas.dev-persona'
const RENEW_BEFORE_MS = 60_000

const SessionContext = createContext<Session | undefined>(undefined)

// The token itself is only ever held in memory. A reload mints a new one from the stored persona.
function restore(): Persona | undefined {
  if (!import.meta.env.DEV) return undefined
  try {
    const stored = sessionStorage.getItem(STORAGE_KEY)
    return stored ? (JSON.parse(stored) as Persona) : undefined
  } catch {
    return undefined
  }
}

export function devTokenSource(persona: Persona): TokenSource {
  let current: Promise<{ value: string; expiresAt: number }> | undefined
  const mint = async () => {
    if (!import.meta.env.DEV) throw new Error('No sign-in is configured for this build')
    const { mintDevToken } = await import('./devTokens')
    return mintDevToken(persona)
  }
  const renew = () => {
    const minting = mint()
    minting.catch(() => {
      if (current === minting) current = undefined
    })
    current = minting
    return minting
  }
  return {
    async get() {
      const token = await (current ?? renew())
      return token.expiresAt - RENEW_BEFORE_MS > Date.now() ? token.value : (await renew()).value
    },
    reset() {
      current = undefined
    },
  }
}

export function SessionProvider({ children, api, persona: initial }: {
  children: ReactNode
  /** Tests pass these in. */
  api?: Api
  persona?: Persona
}) {
  const [persona, setPersona] = useState(() => initial ?? restore())

  const signIn = useCallback((next: Persona) => {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(next))
    setPersona(next)
  }, [])
  const signOut = useCallback(() => {
    sessionStorage.removeItem(STORAGE_KEY)
    setPersona(undefined)
  }, [])

  const session = useMemo<Session>(() => {
    const signedOut: TokenSource = { get: () => Promise.reject(new Error('Not signed in')), reset: () => {} }
    return {
      persona,
      api: api ?? createApi(createRequest(persona ? devTokenSource(persona) : signedOut)),
      signIn,
      signOut,
    }
  }, [api, persona, signIn, signOut])

  return <SessionContext value={session}>{children}</SessionContext>
}

export function useSession() {
  const session = use(SessionContext)
  if (!session) throw new Error('useSession needs a SessionProvider')
  return session
}

export function usePersona() {
  const { persona } = useSession()
  if (!persona) throw new Error('usePersona needs a signed-in user')
  return persona
}

export const useApi = () => useSession().api
