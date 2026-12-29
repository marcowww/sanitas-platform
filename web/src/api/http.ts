/** RFC 9457 problem details, as returned by every service. */
export interface Problem {
  type?: string
  title?: string
  status?: number
  detail?: string
  reasonCode?: string
  correlationId?: string
  outcome?: string
  errors?: { field: string; message: string }[]
}

export class ApiError extends Error {
  constructor(
    /** 0 when no service answered. */
    readonly status: number,
    readonly problem: Problem,
    /** A change was requested and may or may not have been applied. */
    readonly outcomeUnknown: boolean,
    /** False when nothing readable came back from a service, for example a dropped connection. */
    readonly answered: boolean,
  ) {
    super(problem.detail ?? problem.title ?? `HTTP ${status}`)
    this.name = 'ApiError'
  }
}

export interface RequestOptions {
  query?: Record<string, string | number | boolean | undefined>
  body?: unknown
  idempotencyKey?: string
}

export interface TokenSource {
  get(): Promise<string>
  /** Drops the current token, so the next get() returns a new one. */
  reset(): void
}

export type Request = <T>(method: 'GET' | 'POST' | 'PUT', path: string, options?: RequestOptions) => Promise<T>

// Longer than the orchestrator's own retries, so it normally answers first.
const TIMEOUT_MS = 60_000

export function createRequest(tokens: TokenSource): Request {
  return async function request<T>(method: 'GET' | 'POST' | 'PUT', path: string, options: RequestOptions = {}) {
    const query = new URLSearchParams()
    for (const [name, value] of Object.entries(options.query ?? {})) {
      if (value !== undefined) query.set(name, String(value))
    }
    const url = query.size > 0 ? `${path}?${query}` : path

    const send = async () => {
      const headers: Record<string, string> = {
        Accept: 'application/json, application/problem+json',
        Authorization: `Bearer ${await tokens.get()}`,
      }
      if (options.body !== undefined) headers['Content-Type'] = 'application/json'
      if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey
      return call(method, url, headers, options.body)
    }

    let response = await send()
    if (response.status === 401) {
      // Refused before anything was processed, so sending it again with a new token is safe.
      tokens.reset()
      response = await send()
    }
    return read<T>(response, method)
  }
}

export async function call(method: string, url: string, headers: Record<string, string>, body?: unknown) {
  try {
    return await fetch(url, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(TIMEOUT_MS),
    })
  } catch {
    throw new ApiError(0, { title: 'No answer from the server' }, method !== 'GET', false)
  }
}

export async function read<T>(response: Response, method: string): Promise<T> {
  const isWrite = method !== 'GET'
  const isJson = /[/+]json/.test(response.headers.get('Content-Type') ?? '')
  let payload: unknown
  try {
    payload = isJson ? await response.json() : undefined
  } catch {
    throw new ApiError(response.status, { title: 'The answer could not be read' }, isWrite, false)
  }

  if (response.ok) {
    if (response.status !== 204 && !isJson) {
      throw new ApiError(response.status, { title: 'The answer could not be read' }, isWrite, false)
    }
    return payload as T
  }

  if (response.status === 504) {
    // The services never send this themselves: something in between gave up while they may still be working.
    throw new ApiError(504, { title: 'No answer in time' }, isWrite, false)
  }

  const problem = (payload ?? { title: 'The service is not responding' }) as Problem
  const outcomeUnknown =
    isWrite && (problem.outcome === 'UNKNOWN' || response.status === 500 || (response.status > 500 && !isJson))
  throw new ApiError(response.status, problem, outcomeUnknown, isJson)
}
