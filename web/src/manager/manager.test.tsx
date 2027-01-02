import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, test } from 'vitest'
import type { EligibleCarer } from '../api/types'
import { CARER_ID, FACILITY_ID, fakeApi as plainApi, invitation, manager, noAnswer, page, refused, shift, SHIFT_ID, show, submittedShift, unknownOutcome } from '../test/support'

const ada: EligibleCarer = {
  carerId: CARER_ID, firstName: 'Ada', lastName: 'Test', location: 'London', grade: 'RN', qualifications: ['BLS'], distanceMiles: 3.21,
}
const openShift = () => fakeApi({
  booking: async () => shift(),
  shiftInvitations: async () => page(),
  eligibleCarers: async () => page(ada),
  carerName: async () => 'Ada Test',
})
const detail = `/shifts/${SHIFT_ID}`

/** Nobody has asked for the shift, unless the test says so. */
const fakeApi: typeof plainApi = (answers) => plainApi({ shiftRequests: async () => page(), ...answers })

test('books a matching carer and then shows what the service says', async () => {
  const api = openShift()
  api.assignCarer.mockResolvedValue(undefined)
  show(detail, manager, api)
  expect(await screen.findByText(/3\.2 miles away/)).toBeTruthy()
  api.booking.mockResolvedValue(shift({ status: 'BOOKED', assignedCarerId: CARER_ID }))
  await userEvent.click(screen.getByRole('button', { name: 'Book Ada Test' }))
  expect(await screen.findByText('Ada Test is booked.')).toBeTruthy()
  expect(api.assignCarer).toHaveBeenCalledWith(SHIFT_ID, CARER_ID, expect.any(String))
  expect(await screen.findByRole('heading', { name: 'Ada Test' })).toBeTruthy()
  expect(screen.queryByText('Find a carer')).toBeNull()
})

test('explains a refusal in plain words', async () => {
  const api = openShift()
  api.assignCarer.mockRejectedValue(refused(409, { detail: 'internal wording', reasonCode: 'CARER_UNAVAILABLE_OVERLAP' }))
  show(detail, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Book Ada Test' }))
  expect((await screen.findByRole('alert')).textContent).toContain('already booked for another shift')
})

test('says so when the outcome is unknown, and never claims success', async () => {
  const api = openShift()
  api.assignCarer.mockRejectedValue(unknownOutcome())
  show(detail, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Book Ada Test' }))
  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toContain("We don't know if that worked")
  expect(alert.textContent).toContain('corr-1')
  expect(screen.queryByText('Ada Test is booked.')).toBeNull()
  await waitFor(() => expect(api.booking).toHaveBeenCalledTimes(2))
})

test('repeats an unanswered invitation with the same key', async () => {
  const api = openShift()
  api.invite.mockRejectedValueOnce(noAnswer()).mockResolvedValue(invitation())
  show(detail, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Invite Ada Test' }))
  await userEvent.type(screen.getByLabelText('Message (optional)'), 'Can you help?')
  await userEvent.click(screen.getByRole('button', { name: 'Send invitation' }))
  await screen.findByRole('alert')
  await userEvent.click(screen.getByRole('button', { name: 'Send invitation' }))
  await screen.findByText('Invitation sent to Ada Test.')
  const [first, second] = api.invite.mock.calls
  expect(first![0]).toEqual({ bookingId: SHIFT_ID, carerId: CARER_ID, message: 'Can you help?', expiresAt: undefined })
  expect(second).toEqual(first)
})

test('tells apart a list that is not ready, an empty list and an outage', async () => {
  const api = openShift()
  api.eligibleCarers.mockRejectedValueOnce(refused(404)).mockResolvedValueOnce(page()).mockRejectedValueOnce(refused(503))
  show(detail, manager, api)
  expect(await screen.findByText(/isn't ready yet/)).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Refresh' }))
  expect(await screen.findByText('No carers match this shift at the moment.')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Refresh' }))
  expect(await screen.findByText('Temporarily unavailable')).toBeTruthy()
  expect(screen.queryByText('No carers match this shift at the moment.')).toBeNull()
})

test('shows an overdue invitation as expired, and why a carer was a weaker match', async () => {
  const api = openShift()
  api.shiftInvitations.mockResolvedValue(
    page(invitation({ expiresAt: '2025-01-01T00:00:00Z', softExclusionReasons: ['EXCEEDS_CARER_TRAVEL_RADIUS'] })),
  )
  show(detail, manager, api)
  expect(await screen.findByText('Expired')).toBeTruthy()
  expect(screen.getByText('Further than they prefer to travel')).toBeTruthy()
  expect(screen.queryByText('Waiting for an answer')).toBeNull()
})

const submitted = () => fakeApi({
  booking: async () => submittedShift(),
  shiftInvitations: async () => page(),
  carerName: async () => 'Ada Test',
  approveHours: async () => submittedShift(),
})

test('approving sends exactly the hours on screen', async () => {
  const api = submitted()
  show(detail, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Approve hours' }))
  await waitFor(() => expect(api.approveHours).toHaveBeenCalledWith(SHIFT_ID, {
    actualStartTime: '2025-07-10T07:00:12Z', actualEndTime: '2025-07-10T15:05:00Z', breakMinutes: 30, notes: 'Late handover',
  }))
})

test('when the carer corrected the hours meanwhile, the manager sees the new ones and why', async () => {
  const api = submitted()
  api.approveHours.mockRejectedValue(refused(400, { title: 'Validation Failed', detail: 'adjustmentReason is required' }))
  show(detail, manager, api)
  await screen.findByRole('button', { name: 'Approve hours' })
  api.booking.mockResolvedValue(submittedShift({ breakMinutes: 45, timesheetSubmittedAt: '2025-07-10T16:00:00Z' }))
  await userEvent.click(screen.getByRole('button', { name: 'Approve hours' }))
  expect((await screen.findByRole('alert')).textContent).toContain('corrected these hours')
  expect(await screen.findByDisplayValue('45')).toBeTruthy()
})

test('another refusal of the hours is shown as it is', async () => {
  const api = submitted()
  api.approveHours.mockRejectedValue(refused(400, { title: 'Validation Failed', detail: 'Something else is wrong' }))
  show(detail, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Approve hours' }))
  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toContain('Something else is wrong')
  expect(alert.textContent).not.toContain('corrected these hours')
})

test('a later page of invitations is refreshed after a change', async () => {
  const api = openShift()
  api.shiftInvitations.mockImplementation(async (_, number) => ({
    ...page(invitation()), page: number, totalPages: 2, first: number === 0, last: number === 1,
  }))
  api.assignCarer.mockResolvedValue(undefined)
  show(detail, manager, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Next' }))
  await screen.findByText('Page 2 of 2')
  api.shiftInvitations.mockClear()
  await userEvent.click(screen.getByRole('button', { name: 'Book Ada Test' }))
  await screen.findByText('Ada Test is booked.')
  expect(api.shiftInvitations).toHaveBeenCalledWith(SHIFT_ID, 1)
  expect(screen.getByText('Page 2 of 2')).toBeTruthy()
})

test('withdraws an invitation that is still waiting', async () => {
  const api = openShift()
  api.shiftInvitations.mockResolvedValue(page(invitation(), invitation({ id: 'declined', status: 'DECLINED', responseReason: 'On holiday' })))
  api.withdrawInvitation.mockResolvedValue(invitation({ status: 'WITHDRAWN' }))
  show(detail, manager, api)
  expect(await screen.findByText('“On holiday”')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Withdraw' }))
  await userEvent.type(screen.getByRole('textbox'), 'Covered')
  await userEvent.click(screen.getByRole('button', { name: 'Withdraw invitation' }))
  expect(await screen.findByText('Invitation withdrawn.')).toBeTruthy()
  expect(api.withdrawInvitation).toHaveBeenCalledExactlyOnceWith(invitation().id, 'Covered', expect.any(String))
})

test('an unanswered invitation to a filled shift is no longer waiting', async () => {
  const api = submitted()
  api.shiftInvitations.mockResolvedValue(page(invitation()))
  show(detail, manager, api)
  expect(await screen.findByText('No longer needed')).toBeTruthy()
  expect(screen.queryByText('Waiting for an answer')).toBeNull()
})

test('changing submitted hours needs a reason', async () => {
  const api = submitted()
  show(detail, manager, api)
  const pause = await screen.findByLabelText('Break in minutes')
  await userEvent.clear(pause)
  await userEvent.type(pause, '45')
  await userEvent.click(screen.getByRole('button', { name: 'Approve changed hours' }))
  expect(api.approveHours).not.toHaveBeenCalled()
  await userEvent.type(screen.getByLabelText('Why are you changing the submitted hours?'), 'Longer break')
  await userEvent.click(screen.getByRole('button', { name: 'Approve changed hours' }))
  await waitFor(() => expect(api.approveHours).toHaveBeenCalledWith(
    SHIFT_ID, expect.objectContaining({ breakMinutes: 45, adjustmentReason: 'Longer break' }),
  ))
})

test('a shift with submitted hours cannot be cancelled or lose its carer', async () => {
  show(detail, manager, submitted())
  await screen.findByRole('button', { name: 'Approve hours' })
  expect(screen.queryByRole('button', { name: 'Cancel shift' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Remove carer' })).toBeNull()
})

test('adds a shift with local times converted to UTC', async () => {
  const api = openShift()
  api.createBooking.mockResolvedValue(shift())
  show('/shifts/new', manager, api)
  const fill = (label: string | RegExp, value: string) => fireEvent.change(screen.getByLabelText(label), { target: { value } })
  fill('Starts', '2099-07-10T08:00')
  fill('Ends', '2099-07-10T07:00')
  fill('Grade', 'RN')
  fill('Hourly rate (£)', '24.50')
  fill(/Required qualifications/, 'BLS, MEDICATION_ADMIN')
  fill('Location', 'Synthetic Home')
  await userEvent.click(screen.getByRole('button', { name: 'Add shift' }))
  expect((await screen.findByRole('alert')).textContent).toContain('must end after it starts')
  expect(api.createBooking).not.toHaveBeenCalled()

  fill('Ends', '2099-07-10T16:00')
  await userEvent.click(screen.getByRole('button', { name: 'Add shift' }))
  await screen.findByText('Find a carer')
  expect(api.createBooking).toHaveBeenCalledWith({
    facilityId: FACILITY_ID, shift: 'DAY', startTime: '2099-07-10T07:00:00.000Z', endTime: '2099-07-10T15:00:00.000Z',
    grade: 'RN', hourlyRate: 24.5, location: 'Synthetic Home', specialRequirements: undefined,
    requiredQualifications: ['BLS', 'MEDICATION_ADMIN'],
  })
})

test('an open shift that has ended does not claim that no carers match', async () => {
  const api = openShift()
  api.booking.mockResolvedValue(shift({ startTime: '2025-07-10T07:00:00Z', endTime: '2025-07-10T15:00:00Z' }))
  show(detail, manager, api)
  expect(await screen.findByText(/has ended without a carer/)).toBeTruthy()
  expect(screen.getByText('Ended unfilled')).toBeTruthy()
  expect(api.eligibleCarers).not.toHaveBeenCalled()
})

test('lists shifts by status', async () => {
  const api = fakeApi({ bookings: async () => page(submittedShift()), carerName: () => Promise.reject(refused(403)) })
  show('/shifts', manager, api)
  const row = (await screen.findByText('Hours to approve')).closest('tr')!
  expect(within(row).getByText('Carer c0000000')).toBeTruthy()
  await userEvent.click(screen.getByRole('button', { name: 'Open' }))
  await waitFor(() => expect(api.bookings).toHaveBeenLastCalledWith({ status: 'OPEN', page: 0 }))
})
