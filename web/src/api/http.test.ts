import { beforeEach, expect, test, vi } from 'vitest'
import { ApiError, createRequest } from './http'

const fetchMock = vi.fn<typeof fetch>()
const tokens = { get: vi.fn(async () => 'token'), reset: vi.fn() }
const request = createRequest(tokens)

const answer = (status: number, body: unknown, type = 'application/problem+json') =>
  new Response(typeof body === 'string' ? body : JSON.stringify(body), { status, headers: { 'Content-Type': type } })

const failure = async (method: 'GET' | 'POST') => {
  const error = await request(method, '/api/x', method === 'POST' ? { body: {} } : {}).catch((caught: unknown) => caught)
  expect(error).toBeInstanceOf(ApiError)
  return error as ApiError
}

beforeEach(() => {
  fetchMock.mockReset()
  tokens.reset.mockClear()
  vi.stubGlobal('fetch', fetchMock)
})

test('sends the token, the query and the idempotency key', async () => {
  fetchMock.mockResolvedValue(answer(200, { ok: true }, 'application/json'))
  await request('POST', '/api/x', { query: { page: 0, status: undefined }, body: { a: 1 }, idempotencyKey: 'key-1' })
  const [url, init] = fetchMock.mock.calls[0]!
  expect(url).toBe('/api/x?page=0')
  expect(init).toMatchObject({ body: '{"a":1}', headers: { Authorization: 'Bearer token', 'Idempotency-Key': 'key-1' } })
})

test('a refused change is known not to have happened', async () => {
  fetchMock.mockResolvedValue(answer(409, { detail: 'No', reasonCode: 'SHIFT_NOT_OPEN' }))
  expect(await failure('POST')).toMatchObject({ status: 409, outcomeUnknown: false, answered: true, problem: { reasonCode: 'SHIFT_NOT_OPEN' } })
})

test.each([
  ['the service says so', () => Promise.resolve(answer(500, { outcome: 'UNKNOWN' })), true],
  ['the service failed unexpectedly', () => Promise.resolve(answer(500, { title: 'Internal' })), true],
  ['the connection drops', () => Promise.reject(new TypeError('network')), false],
  ['a proxy answers instead', () => Promise.resolve(answer(502, 'Bad gateway', 'text/plain')), false],
  ['a gateway gives up waiting', () => Promise.resolve(answer(504, { title: 'Gateway Timeout' })), false],
  ['a success cannot be read', () => Promise.resolve(answer(200, '{"half":', 'application/json')), false],
])('the outcome of a change is unknown when %s', async (_, respond, answered) => {
  fetchMock.mockImplementation(respond)
  expect(await failure('POST')).toMatchObject({ outcomeUnknown: true, answered })
})

test('a dependency reported as unavailable is a definite answer', async () => {
  fetchMock.mockImplementation(async () => answer(502, { title: 'Upstream Service Error' }))
  expect(await failure('POST')).toMatchObject({ outcomeUnknown: false, answered: true })
})

test('reading never has an unknown outcome', async () => {
  fetchMock.mockRejectedValue(new TypeError('network'))
  expect((await failure('GET')).outcomeUnknown).toBe(false)
})

test('a 401 gets a new token once, then fails', async () => {
  fetchMock.mockImplementation(async () => answer(401, { title: 'Unauthorized' }))
  expect((await failure('POST')).status).toBe(401)
  expect(fetchMock).toHaveBeenCalledTimes(2)
  expect(tokens.reset).toHaveBeenCalledTimes(1)
})
