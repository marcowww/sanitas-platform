import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError } from '../api/http'

export interface Loaded<T> {
  data?: T
  error?: ApiError
  loading: boolean
  reload: () => void
}

export function asApiError(error: unknown) {
  if (error instanceof ApiError) return error
  console.error(error)
  return new ApiError(0, { title: 'Something went wrong in this page' }, false, false)
}

/** Loads on mount and whenever `key` changes. A failed load clears the data, so old values never look current. */
export function useLoad<T>(key: string, load: () => Promise<T>): Loaded<T> {
  const [state, setState] = useState<{ key: string; data?: T; error?: ApiError; loading: boolean }>({
    key,
    loading: true,
  })
  const latest = useRef(load)
  latest.current = load
  const run = useRef(0)

  const reload = useCallback(() => {
    const current = ++run.current
    setState((previous) => ({ key, data: previous.key === key ? previous.data : undefined, loading: true }))
    latest.current().then(
      (data) => current === run.current && setState({ key, data, loading: false }),
      (error: unknown) => current === run.current && setState({ key, error: asApiError(error), loading: false }),
    )
  }, [key])

  useEffect(() => {
    reload()
    return () => {
      run.current++
    }
  }, [reload])

  const isCurrent = state.key === key
  return { data: isCurrent ? state.data : undefined, error: isCurrent ? state.error : undefined, loading: !isCurrent || state.loading, reload }
}
