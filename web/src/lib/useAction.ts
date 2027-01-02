import { useCallback, useRef, useState } from 'react'
import type { ApiError } from '../api/http'
import { asApiError } from './useLoad'

export interface Action {
  busy: boolean
  error?: ApiError
  success?: string
  /**
   * Runs one change at a time and resolves to whether it succeeded. `signature` identifies what is being
   * asked for: repeating the same request after no answer reuses its idempotency key. `success` can depend
   * on what the service answered.
   */
  run: <T>(signature: string, change: (idempotencyKey: string) => Promise<T>, success: string | ((result: T) => string)) => Promise<boolean>
}

/** `onSettled` runs after success and failure, so the page shows what the services now say. */
export function useAction(onSettled?: () => void): Action {
  const [state, setState] = useState<{ busy: boolean; error?: ApiError; success?: string }>({ busy: false })
  const busy = useRef(false)
  const unanswered = useRef<{ signature: string; key: string }>(undefined)
  const settled = useRef(onSettled)
  settled.current = onSettled

  const run = useCallback<Action['run']>(async (signature, change, success) => {
    if (busy.current) return false
    busy.current = true
    setState({ busy: true })

    const key = unanswered.current?.signature === signature ? unanswered.current.key : crypto.randomUUID()
    unanswered.current = undefined
    try {
      const result = await change(key)
      setState({ busy: false, success: typeof success === 'function' ? success(result) : success })
      return true
    } catch (caught) {
      const error = asApiError(caught)
      // Once a service has answered, the orchestrator treats the key as used up.
      if (!error.answered) unanswered.current = { signature, key }
      setState({ busy: false, error })
      return false
    } finally {
      busy.current = false
      settled.current?.()
    }
  }, [])

  return { ...state, run }
}
