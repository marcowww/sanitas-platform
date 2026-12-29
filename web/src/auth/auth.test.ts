import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { createRequest } from '../api/http'
import { carer } from '../test/support'
import { devTokenSource } from './session'
import { parseManifest } from './testData'

const fetchMock = vi.fn<typeof fetch>()
const token = (value: string) =>
  new Response(JSON.stringify({ access_token: value, expires_in: 3600 }), { headers: { 'Content-Type': 'application/json' } })

beforeEach(() => {
  fetchMock.mockReset()
  vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => void vi.useRealTimers())

test('asks only for the access the persona has, shares one token and renews it before it expires', async () => {
  vi.useFakeTimers({ toFake: ['Date'] })
  fetchMock.mockResolvedValueOnce(token('one')).mockResolvedValueOnce(token('two'))
  const tokens = devTokenSource(carer)
  expect(await Promise.all([tokens.get(), tokens.get()])).toEqual(['one', 'one'])
  expect(fetchMock).toHaveBeenCalledTimes(1)
  expect(JSON.parse(String(fetchMock.mock.calls[0]![1]!.body))).toEqual({
    sub: 'web-carer', roles: ['CARER'], orgId: carer.organisationId, carerId: carer.carerId, expiresInSeconds: 3600,
  })
  vi.setSystemTime(Date.now() + 3_550_000)
  expect(await tokens.get()).toBe('two')
})

test('when sign-in fails the change was never sent, so its outcome is known', async () => {
  fetchMock.mockRejectedValue(new TypeError('network'))
  const change = createRequest(devTokenSource(carer))('POST', '/api/x', { body: {} })
  await expect(change).rejects.toMatchObject({ outcomeUnknown: false, problem: { title: 'Sign-in failed' } })
  expect(fetchMock.mock.calls.every(([url]) => url === '/dev/tokens')).toBe(true)
})

test('reads only organisations from a manifest and refuses anything malformed', () => {
  const organisation = { organisationId: carer.organisationId, facilityIds: [carer.carerId!] }
  expect(parseManifest(JSON.stringify({ organisations: [{ ...organisation, orgIndex: 0 }], carers: {} }))).toEqual([organisation])
  for (const text of ['nope', 'null', '{}', '{"organisations":[null]}', '{"organisations":[{"organisationId":"x","facilityIds":[]}]}']) {
    expect(() => parseManifest(text)).toThrow()
  }
})
