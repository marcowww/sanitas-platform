import { act, renderHook } from '@testing-library/react'
import { expect, test, vi } from 'vitest'
import { noAnswer, refused } from '../test/support'
import { useAction } from './useAction'

test('repeating an unanswered request reuses its key, and nothing else does', async () => {
  const keys: string[] = []
  const { result } = renderHook(() => useAction())
  const run = (signature: string, error?: Error) =>
    act(() => result.current.run(signature, async (key) => {
      keys.push(key)
      if (error) throw error
    }, 'Done'))

  await run('book:a', noAnswer())
  await run('book:a', refused(409))
  await run('book:a', noAnswer())
  await run('book:b')
  expect(keys[1]).toBe(keys[0])
  expect(new Set(keys).size).toBe(3)
})

test('a second click while busy does nothing, and settling always refreshes', async () => {
  const settled = vi.fn()
  const { result } = renderHook(() => useAction(settled))
  let finish = () => {}
  const change = vi.fn(() => new Promise<void>((resolve) => { finish = resolve }))
  await act(async () => {
    const first = result.current.run('a', change, 'Done')
    expect(await result.current.run('a', change, 'Done')).toBe(false)
    finish()
    await first
  })
  expect(change).toHaveBeenCalledTimes(1)
  expect(settled).toHaveBeenCalledTimes(1)
  expect(result.current.success).toBe('Done')
})
