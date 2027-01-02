import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, test } from 'vitest'
import type { Api } from '../api/endpoints'
import type { Carer, EligibleCarer, ShiftRequest } from '../api/types'
import { CARER_ID, fakeApi, invitation, manager, page, refused, shift, SHIFT_ID, shiftRequest, show, unknownOutcome } from '../test/support'

const SHIFT = `/shifts/${SHIFT_ID}`
const SECOND = 'c0000000-0000-4000-8000-000000000002'
const names: Record<string, string> = { [CARER_ID]: 'Ada Test', [SECOND]: 'Ben Test' }
const other: EligibleCarer = {
  carerId: 'c0000000-0000-4000-8000-000000000003', firstName: 'Cleo', lastName: 'Test', location: 'London', grade: 'RN', qualifications: ['BLS'], distanceMiles: 2,
}
const first = shiftRequest({ way: 'APPLY', askedAt: '2099-01-08T08:00:00Z' })
const second = shiftRequest({ id: 'second', carerId: SECOND, way: 'APPLY', askedAt: '2099-01-08T09:00:00Z' })

const only = (...requests: ShiftRequest[]): Api['shiftRequests'] => async ({ state }) =>
  page(...requests.filter((request) => !state || request.state === state))

const withRequests = (requests: ShiftRequest[], changes: Partial<Api> = {}) => fakeApi({
  booking: async () => shift({ status: requests.some((r) => r.way === 'HOLD') ? 'HELD' : 'OPEN' }),
  shiftInvitations: async () => page(), eligibleCarers: async () => page(other), shiftRequests: only(...requests),
  carerName: async (id) => names[id]!,
  carer: async (id) => ({ id, grade: 'RN', qualifications: ['BLS', 'ACLS'], location: 'Leeds' }) as Carer, ...changes,
})
const row = async (name: string) => within((await screen.findByText(name, { selector: 'strong' })).closest('li')!)

test('a held shift shows who holds it and until when, and accepting books that carer', async () => {
  const api = withRequests([shiftRequest()])
  api.acceptRequest.mockResolvedValue(shiftRequest({ state: 'ACCEPTED' }))
  show(SHIFT, manager, api)
  const ada = await row('Ada Test')
  expect(ada.getByText(/Held for them until/).textContent).toMatch(/Thu,? 8 Jan 2099, 20:00/)
  expect(await ada.findByText('RN, BLS, Leeds')).toBeTruthy()
  expect(screen.getByText('Held for a carer')).toBeTruthy()
  api.booking.mockResolvedValue(shift({ status: 'BOOKED', assignedCarerId: CARER_ID }))
  api.shiftRequests.mockImplementation(only(shiftRequest({ state: 'ACCEPTED' })))
  await userEvent.click(ada.getByRole('button', { name: /^Accept and book/ }))
  expect(await screen.findByText('The carer is booked.')).toBeTruthy()
  expect(await screen.findByText('Nobody is waiting for an answer.')).toBeTruthy()
  expect(api.acceptRequest).toHaveBeenCalledExactlyOnceWith(shiftRequest().id)
})

test('with several applicants the first who asked is on top, and the page says what happens to the others', async () => {
  show(SHIFT, manager, withRequests([second, first]))
  const people = await screen.findAllByText(/^(Ada|Ben) Test$/, { selector: 'strong' })
  expect(people.map((person) => person.textContent)).toEqual(['Ada Test', 'Ben Test'])
  expect(screen.getByText(/the others are told that you chose someone else/)).toBeTruthy()
})

test.each([[undefined, ''], ['We found someone closer', 'We found someone closer']])('declines with the reason %s', async (reason, typed) => {
  const api = withRequests([shiftRequest()])
  api.declineRequest.mockResolvedValue(shiftRequest({ state: 'DECLINED' }))
  show(SHIFT, manager, api)
  await userEvent.click((await row('Ada Test')).getByRole('button', { name: 'Decline' }))
  if (typed) await userEvent.type(screen.getByLabelText(/the carer reads this/), typed)
  await userEvent.click(screen.getByRole('button', { name: 'Decline request' }))
  expect(await screen.findByText(/^Request declined\./)).toBeTruthy()
  expect(api.declineRequest).toHaveBeenCalledExactlyOnceWith(shiftRequest().id, reason)
})

test.each([
  ['answered by someone else', refused(409, { reasonCode: 'REQUEST_NOT_WAITING' }), 'already answered, or the carer withdrew it'],
  ['out of time', refused(409, { reasonCode: 'REQUEST_EXPIRED' }), 'The time to answer was up'],
  ['no longer suitable', refused(409, { reasonCode: 'CARER_NOT_ELIGIBLE' }), 'nobody was booked'],
  ['booked elsewhere', refused(409, { reasonCode: 'CARER_UNAVAILABLE_OVERLAP' }), 'already booked for another shift at that time'],
  ['unknown', unknownOutcome(), "We don't know if that worked"],
])('accepting a request that is %s never says booked, and shows what the service says now', async (_, error, text) => {
  const api = withRequests([shiftRequest()])
  api.acceptRequest.mockRejectedValue(error)
  show(SHIFT, manager, api)
  await userEvent.click((await row('Ada Test')).getByRole('button', { name: /^Accept/ }))
  expect((await screen.findByRole('alert')).textContent).toContain(text)
  expect(screen.queryByText('The carer is booked.')).toBeNull()
  await waitFor(() => expect(api.booking).toHaveBeenCalledTimes(2))
})

test('a carer whose time is still being reserved cannot be answered yet', async () => {
  show(SHIFT, manager, withRequests([shiftRequest({ beingReserved: true })]))
  const ada = await row('Ada Test')
  expect(ada.getByText(/you can't answer yet/)).toBeTruthy()
  expect(ada.queryByRole('button', { name: /accept|decline/i })).toBeNull()
})

test('inviting someone else declines who is waiting only after the page has said so', async () => {
  const ada = { ...other, carerId: CARER_ID, firstName: 'Ada' }
  const api = withRequests([first, second], { invite: async () => invitation(), eligibleCarers: async () => page(ada, other) })
  show(SHIFT, manager, api)
  expect((await screen.findByText(/2 carers are waiting for your answer/)).textContent).toContain('They can ask again')
  await screen.findByText('Cleo Test')
  expect(screen.queryByRole('button', { name: 'Book Cleo Test' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Invite Ada Test' })).toBeNull()
  await userEvent.click(screen.getByRole('button', { name: 'Invite Cleo Test' }))
  await userEvent.click(screen.getByRole('button', { name: 'Decline who is waiting and invite' }))
  await waitFor(() => expect(api.invite).toHaveBeenCalledExactlyOnceWith(
    { bookingId: SHIFT_ID, carerId: other.carerId, declineWaiting: true }, expect.any(String)))
})

test('a carer who asks just before an invitation is not declined unseen', async () => {
  const api = withRequests([])
  api.invite.mockRejectedValue(refused(409, { reasonCode: 'CARERS_WAITING' }))
  show(SHIFT, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Invite Cleo Test' }))
  api.shiftRequests.mockImplementation(only(first))
  await userEvent.click(screen.getByRole('button', { name: 'Send invitation' }))
  expect((await screen.findByRole('alert')).textContent).toContain('Carers are waiting for an answer')
  expect(api.invite.mock.calls[0]![0]).not.toHaveProperty('declineWaiting')
  expect(await screen.findByText(/A carer is waiting for your answer/)).toBeTruthy()
})

test('earlier requests say how they ended', async () => {
  show(SHIFT, manager, withRequests([
    shiftRequest({ id: '1', state: 'DECLINED', declinedToInvite: true }), shiftRequest({ id: '2', state: 'DECLINED', declineReason: 'Too far away' }),
    shiftRequest({ id: '3', state: 'CLOSED', closeReason: 'TERMS_CHANGED' }), shiftRequest({ id: '4', state: 'EXPIRED' }),
  ], { booking: async () => shift() }))
  await userEvent.click(await screen.findByText('Earlier requests'))
  expect(screen.getByText(/Declined to invite someone else/)).toBeTruthy()
  expect(screen.getByText('“Too far away”')).toBeTruthy()
  expect(screen.getByText(/Closed because the shift changed/)).toBeTruthy()
  expect(screen.getByText(/Nobody answered in time/)).toBeTruthy()
})

test('the list of requests reads every page and puts the one that runs out first on top', async () => {
  const api = fakeApi({ carerName: async (id) => names[id]! })
  api.shiftRequests.mockImplementation(async ({ state, page: number }) => state !== 'WAITING' ? page()
    : { ...page(number ? shiftRequest({ deadline: '2099-01-08T10:00:00Z' }) : second), page: number, totalPages: 2, first: !number, last: number === 1 })
  show('/requests', manager, api)
  await screen.findByText('Ada Test')
  const [, top, next] = screen.getAllByRole('row')
  expect(top!.textContent).toContain('Ada Test')
  expect(next!.textContent).toContain('Ben Test')
  expect(within(top!).getByRole('link').getAttribute('href')).toBe(SHIFT)
})

test('a request that moves to the next page while the list is read is shown once', async () => {
  const api = fakeApi({ carerName: async (id) => names[id]! })
  api.shiftRequests.mockImplementation(async ({ state, page: number }) => state !== 'WAITING' ? page()
    : { ...page(...(number ? [second, first] : [second])), page: number, totalPages: 2, first: !number, last: number === 1 })
  show('/requests', manager, api)
  await screen.findByText('Ada Test')
  expect(screen.getAllByRole('row')).toHaveLength(3)
  expect(screen.getAllByText('Ben Test')).toHaveLength(1)
})

test('a request that changes state while the list is read is shown once, as it was read last', async () => {
  const api = fakeApi({ carerName: async (id) => names[id]! })
  api.shiftRequests.mockImplementation(async ({ state }) => page(state === 'WAITING' ? first : { ...first, state: 'CHOSEN', beingReserved: true }))
  show('/requests', manager, api)
  expect(await screen.findByText('Being booked')).toBeTruthy()
  expect(screen.getAllByRole('row')).toHaveLength(2)
})

test.each([
  ['Being booked', { state: 'CHOSEN', way: 'APPLY' }],
  ['Not held yet', { state: 'WAITING', way: 'HOLD' }],
] as const)('the list says "%s" instead of counting down when nobody can answer', async (text, changes) => {
  show('/requests', manager, withRequests([shiftRequest({ ...changes, beingReserved: true, deadline: '2025-01-01T08:00:00Z' })]))
  expect(await screen.findByText(text)).toBeTruthy()
  expect(screen.queryByText(/time is up|left\./)).toBeNull()
})
