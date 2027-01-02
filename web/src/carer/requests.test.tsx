import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, expect, test, vi } from 'vitest'
import type { Api } from '../api/endpoints'
import type { ShiftRequest } from '../api/types'
import { carer, CARER_ID, fakeApi, noAnswer, options, page, refused, shift, SHIFT_ID, shiftRequest, show, unknownOutcome } from '../test/support'

const SHIFT = `/open-shifts/${SHIFT_ID}`
const openShift = (changes: Partial<Api> = {}) =>
  fakeApi({ booking: async () => shift(), shiftRequestOptions: async () => options(), shiftRequests: async () => page(), ...changes })
const button = (name: string) => screen.findByRole('button', { name })
const ask = async () => {
  await userEvent.click(await button('Take this shift'))
  await userEvent.click(await button('Yes, ask for this shift'))
}

afterEach(() => {
  vi.useRealTimers()
})

test('a carer takes a shift, sees until when the care home can answer, and is not told they are booked', async () => {
  const api = openShift()
  api.takeShift.mockResolvedValue(shiftRequest())
  show(SHIFT, carer, api)
  await userEvent.click(await button('Take this shift'))
  expect(api.takeShift).not.toHaveBeenCalled()
  expect(screen.getByText(/The shift is held for you while the care home decides/).textContent).toMatch(/until Thu,? 8 Jan 2099, 20:00 to answer/)
  api.shiftRequests.mockResolvedValue(page(shiftRequest()))
  await userEvent.click(screen.getByRole('button', { name: 'Yes, ask for this shift' }))
  const status = await screen.findByText(/has until Thu,? 8 Jan 2099, 20:00 to answer/, { selector: '.notice-good' })
  expect(status.textContent).toContain('The shift is held for you. You\'re not booked yet')
  expect(api.takeShift).toHaveBeenCalledExactlyOnceWith(SHIFT_ID, 3, expect.any(String))
  expect(await button('Withdraw my request')).toBeTruthy()
  expect(document.body.textContent).not.toMatch(/You're booked|yours/)
})

test('applying says that other carers can apply too', async () => {
  const api = openShift({ shiftRequestOptions: async () => options({ way: 'APPLY' }) })
  api.takeShift.mockResolvedValue(shiftRequest({ way: 'APPLY' }))
  show(SHIFT, carer, api)
  await userEvent.click(await button('Apply for this shift'))
  expect(screen.getByText(/Other carers can apply too/)).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Yes, apply' }))
  expect(await screen.findByText(/You applied for this shift\. You're not booked yet/)).toBeTruthy()
})

test.each<[string, Partial<ShiftRequest>, RegExp]>([
  ['still being reserved', { beingReserved: true }, /isn't held for you yet/],
  ['accepted in the meantime', { state: 'ACCEPTED' }, /The care home accepted\. You're booked/],
  ['ended in the meantime', { state: 'EXPIRED' }, /didn't answer in time/],
])('an answer that the request is %s is not shown as held', async (_, changes, text) => {
  const api = openShift()
  api.takeShift.mockResolvedValue(shiftRequest(changes))
  show(SHIFT, carer, api)
  await ask()
  expect(await screen.findByText(text, { selector: '.notice-good' })).toBeTruthy()
  expect(screen.queryByText(/The shift is held for you\./)).toBeNull()
})

const REFUSALS: [string, RegExp][] = [
  ['SHIFT_NOT_OPEN', /Someone else was quicker/],
  ['SHIFT_NOT_AVAILABLE_NOW', /isn't open right now\. It comes back to your list/],
  ['REQUESTS_OFF', /Invitation only/],
  ['CARER_UNAVAILABLE_OVERLAP', /already have a shift at that time/],
  ['CARER_NOT_ELIGIBLE', /don't meet all of its requirements/],
  ['REQUEST_LIMIT_REACHED', /already waiting for an answer on another shift/],
  ['APPLICANT_LIMIT_REACHED', /Enough carers have applied/],
  ['REQUEST_TOO_LATE', /starts too soon/],
  ['REQUEST_DECLINED_BEFORE', /already declined your request/],
  ['SHIFT_TERMS_CHANGED', /has just changed, so nothing was sent/],
  ['TRY_AGAIN_SHORTLY', /still finishing/],
]

test.each(REFUSALS)('%s is explained after asking', async (reasonCode, text) => {
  const api = openShift()
  api.takeShift.mockRejectedValue(refused(409, { reasonCode, detail: 'technical text' }))
  show(SHIFT, carer, api)
  await ask()
  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toMatch(text)
  expect(alert.textContent).not.toContain('technical text')
})

test.each(REFUSALS)('%s is explained before asking, without a button', async (reasonCode, text) => {
  show(SHIFT, carer, openShift({ shiftRequestOptions: async () => options({ canRequest: false, reasonCode, way: null, answerBy: null }) }))
  expect(await screen.findByText(text)).toBeTruthy()
  expect(screen.queryByRole('button', { name: /take|apply/i })).toBeNull()
})

test('at the limit, the page names the shift they are waiting for', async () => {
  const api = openShift({ shiftRequestOptions: async () => options({ canRequest: false, reasonCode: 'REQUEST_LIMIT_REACHED' }) })
  api.shiftRequests.mockImplementation(async ({ state }) => state ? page(shiftRequest({ bookingId: 'other', startTime: '2099-01-17T08:00:00Z' })) : page())
  show(SHIFT, carer, api)
  expect(await screen.findByText(/waiting for an answer on your shift on Sat,? 17 Jan 2099/)).toBeTruthy()
  expect(screen.getByRole('link', { name: 'See my requests' }).getAttribute('href')).toBe('/my-shifts/requests')
})

test('without an answer the page says so, and trying again reuses the key', async () => {
  const api = openShift()
  api.takeShift.mockRejectedValueOnce(noAnswer()).mockRejectedValueOnce(unknownOutcome()).mockResolvedValue(shiftRequest())
  show(SHIFT, carer, api)
  await ask()
  expect((await screen.findByRole('alert')).textContent).toContain("We don't know if that worked")
  await userEvent.click(await button('Yes, ask for this shift'))
  await waitFor(() => expect(api.takeShift).toHaveBeenCalledTimes(2))
  const [first, second] = api.takeShift.mock.calls
  expect(second).toEqual(first)
  expect((await screen.findByRole('alert')).textContent).toContain("We don't know if that worked")
  expect(screen.queryByText(/The shift is held for you\./)).toBeNull()
})

test('a shift that someone else holds is not shown as an error', async () => {
  show(SHIFT, carer, openShift({ booking: () => Promise.reject(refused(403)) }))
  expect(await screen.findByText(/isn't open right now/)).toBeTruthy()
  expect(screen.queryByRole('alert')).toBeNull()
})

test('a carer who was just too late reads it once', async () => {
  const api = openShift()
  api.takeShift.mockRejectedValue(refused(409, { reasonCode: 'SHIFT_NOT_AVAILABLE_NOW' }))
  show(SHIFT, carer, api)
  await userEvent.click(await button('Take this shift'))
  api.booking.mockRejectedValue(refused(403))
  await userEvent.click(await button('Yes, ask for this shift'))
  await waitFor(() => expect(screen.queryByText('Synthetic Home')).toBeNull())
  expect(screen.getAllByText(/isn't open right now/)).toHaveLength(1)
})

test('while an earlier change is finishing, the carer can check again', async () => {
  const api = openShift({ shiftRequestOptions: async () => options({ canRequest: false, reasonCode: 'TRY_AGAIN_SHORTLY' }) })
  show(SHIFT, carer, api)
  await screen.findByText(/still finishing/)
  api.shiftRequestOptions.mockResolvedValue(options())
  await userEvent.click(await button('Check again'))
  expect(await button('Take this shift')).toBeTruthy()
})

test('a shift that could not be loaded is not shown as closed', async () => {
  show(SHIFT, carer, openShift({ booking: () => Promise.reject(refused(503)) }))
  expect((await screen.findByRole('alert')).textContent).toContain('Temporarily unavailable')
  expect(screen.queryByText(/isn't open right now/)).toBeNull()
})

test('says booked only when the shift itself says so', async () => {
  const request = async () => page(shiftRequest({ state: 'ACCEPTED' }))
  show(SHIFT, carer, openShift({ booking: async () => shift({ status: 'BOOKED', assignedCarerId: CARER_ID }), shiftRequests: request }))
  expect(await screen.findByText(/You're booked for this shift/)).toBeTruthy()
})

test('when the time is up, the page asks the service what happened', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true, now: new Date('2099-01-08T18:47:30Z') })
  const api = openShift({ shiftRequests: async () => page(shiftRequest()) })
  show(SHIFT, carer, api)
  expect(await screen.findByText('1 hour 12 minutes left.')).toBeTruthy()
  api.shiftRequests.mockResolvedValue(page(shiftRequest({ state: 'EXPIRED' })))
  await act(() => vi.advanceTimersByTimeAsync(72 * 60_000))
  expect(api.shiftRequests).toHaveBeenCalledTimes(1)
  await act(() => vi.advanceTimersByTimeAsync(60_000))
  expect(await screen.findByText("The care home didn't answer in time.")).toBeTruthy()
  expect(await button('Take this shift')).toBeTruthy()
})

test('when the shift changes while the carer checks it, they see the new details before they can confirm', async () => {
  const api = openShift()
  show(SHIFT, carer, api)
  await button('Take this shift')
  let answer: (value: ReturnType<typeof shift>) => void = () => {}
  api.booking.mockReturnValue(new Promise((resolve) => { answer = resolve }))
  await userEvent.click(screen.getByRole('button', { name: 'Take this shift' }))
  expect((screen.getByRole('button', { name: 'Yes, ask for this shift' }) as HTMLButtonElement).disabled).toBe(true)
  await act(async () => answer(shift({ termsVersion: 4, hourlyRate: 20 })))
  expect(await screen.findByText(/has just changed\. Check the details/)).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Yes, ask for this shift' })).toBeNull()
  expect(api.takeShift).not.toHaveBeenCalled()
  api.booking.mockResolvedValue(shift({ termsVersion: 4, hourlyRate: 20 }))
  api.takeShift.mockResolvedValue(shiftRequest())
  await userEvent.click(screen.getByRole('button', { name: 'Take this shift' }))
  await waitFor(() => expect((screen.getByRole('button', { name: 'Yes, ask for this shift' }) as HTMLButtonElement).disabled).toBe(false))
  await userEvent.click(screen.getByRole('button', { name: 'Yes, ask for this shift' }))
  await waitFor(() => expect(api.takeShift).toHaveBeenCalledExactlyOnceWith(SHIFT_ID, 4, expect.any(String)))
})

test.each([
  ['SHIFT_CANCELLED', 'The care home cancelled this shift.', false],
  ['OTHER_CARER_CHOSEN', 'The care home chose someone else.', false],
  ['TERMS_CHANGED', /The shift changed, so your request was closed/, true],
] as const)('a hidden shift after %s only promises to come back when it can', async (closeReason, text, comesBack) => {
  show(SHIFT, carer, openShift({
    booking: () => Promise.reject(refused(403)), shiftRequests: async () => page(shiftRequest({ state: 'CLOSED', closeReason })),
  }))
  expect(await screen.findByText(text)).toBeTruthy()
  expect(screen.queryByText(/comes back to your list/) !== null).toBe(comesBack)
})

test('after the time is up, the page asks a few times and then leaves it to the carer', async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true, now: new Date('2099-01-08T19:59:55Z') })
  const api = openShift({ shiftRequests: async () => page(shiftRequest({ state: 'CHOSEN', way: 'APPLY' })) })
  show(SHIFT, carer, api)
  await button('Withdraw my request')
  await act(() => vi.advanceTimersByTimeAsync(120_000))
  const asked = api.shiftRequests.mock.calls.length
  expect(asked).toBe(4)
  await act(() => vi.advanceTimersByTimeAsync(600_000))
  expect(api.shiftRequests).toHaveBeenCalledTimes(asked)
  await userEvent.click(await button('Check again'))
  expect(api.shiftRequests).toHaveBeenCalledTimes(asked + 1)
})

test('requests: waiting ones first, with withdraw, then how the others ended', async () => {
  const waiting = shiftRequest()
  const ended = [
    shiftRequest({ id: '2', state: 'DECLINED', declineReason: 'We found someone closer' }),
    shiftRequest({ id: '3', state: 'CLOSED', closeReason: 'OTHER_CARER_CHOSEN' }),
    shiftRequest({ id: '4', state: 'EXPIRED' }),
  ]
  const api = fakeApi()
  api.shiftRequests.mockImplementation(async ({ state }) => state === 'WAITING' ? page(waiting) : state ? page() : page(waiting, ...ended))
  show('/my-shifts/requests', carer, api)
  expect(await screen.findByText('Reason: “We found someone closer”')).toBeTruthy()
  expect(screen.getByText('The care home chose someone else.')).toBeTruthy()
  expect(screen.getByText("The care home didn't answer in time.")).toBeTruthy()
  expect(await screen.findAllByRole('listitem')).toHaveLength(4)
  expect(screen.getAllByText('Waiting for an answer', { selector: '.badge' })).toHaveLength(1)
  const first = within(screen.getAllByRole('listitem')[0]!)
  await userEvent.click(first.getByRole('button', { name: 'Withdraw my request' }))
  expect(api.withdrawRequest).not.toHaveBeenCalled()
  api.withdrawRequest.mockResolvedValue(shiftRequest({ state: 'WITHDRAWN' }))
  api.shiftRequests.mockImplementation(async ({ state }) => state ? page() : page(shiftRequest({ state: 'WITHDRAWN' }), ...ended))
  await userEvent.click(first.getByRole('button', { name: 'Yes, withdraw' }))
  expect(await screen.findByText('You withdrew your request.', { selector: '.notice-good' })).toBeTruthy()
  expect(await screen.findByText(/You're not waiting for an answer/)).toBeTruthy()
})

test('withdrawing just after the care home accepted shows what really happened', async () => {
  const api = fakeApi()
  api.shiftRequests.mockImplementation(async ({ state }) => state === 'CHOSEN' ? page() : page(shiftRequest()))
  api.withdrawRequest.mockRejectedValue(refused(409, { reasonCode: 'REQUEST_NOT_WAITING' }))
  show('/my-shifts/requests', carer, api)
  await userEvent.click(await button('Withdraw my request'))
  api.shiftRequests.mockImplementation(async ({ state }) => state ? page() : page(shiftRequest({ state: 'ACCEPTED' })))
  await userEvent.click(await button('Yes, withdraw'))
  expect((await screen.findByRole('alert')).textContent).toContain('already answered or closed')
  expect(await screen.findByText('The care home accepted your request.')).toBeTruthy()
  expect(screen.queryByText('You withdrew your request.')).toBeNull()
})
