import { ApiError, call, read } from '../api/http'
import type { Persona } from './session'

/** Mints a synthetic token from dev-auth-server. Only imported by the dev server build. */
export async function mintDevToken(persona: Persona) {
  try {
    return await mint(persona)
  } catch {
    // Without a token the caller's request is never sent, so its outcome is known: nothing changed.
    throw new ApiError(0, { title: 'Sign-in failed', detail: 'The local sign-in server did not issue a token.' }, false, true)
  }
}

async function mint(persona: Persona) {
  const response = await call('POST', '/dev/tokens', { 'Content-Type': 'application/json' }, {
    sub: persona.subject,
    roles: [persona.role],
    orgId: persona.organisationId,
    facilityIds: persona.facilityIds.length > 0 ? persona.facilityIds : undefined,
    carerId: persona.carerId,
    expiresInSeconds: 3600,
  })
  const token = await read<{ access_token: string; expires_in: number }>(response, 'GET')
  return { value: token.access_token, expiresAt: Date.now() + token.expires_in * 1000 }
}
