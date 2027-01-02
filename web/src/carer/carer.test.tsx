import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, test } from 'vitest'
import type { Carer } from '../api/types'
import { carer, CARER_ID, fakeApi, invitation, page, refused, shift, SHIFT_ID, show, submittedShift, unknownOutcome } from '../test/support'

const profile: Carer = {
  id: CARER_ID, firstName: 'Ada', lastName: 'Test', location: 'London', grade: 'RN', qualifications: ['BLS'], maxTravelDistance: 20, status: 'ACTIVE',
}

test('accepts an invitation and says the shift is booked', async () => {
  const api = fakeApi({ carerInvitations: async () => page(invitation({ message: 'Can you help?' })), answerInvitation: async () => invitation({ status: 'ACCEPTED' }) })
  show('/invitations', carer, api)
  expect(await screen.findByText('“Can you help?”')).toBeTruthy()
  api.carerInvitations.mockResolvedValue(page())
  await userEvent.click(screen.getByRole('button', { name: 'Accept shift' }))
  expect(await screen.findByText(/You're booked/)).toBeTruthy()
  expect(await screen.findByText('No invitations are waiting for you.')).toBeTruthy()
  expect(api.answerInvitation).toHaveBeenCalledExactlyOnceWith(invitation().id, 'ACCEPT', undefined, expect.any(String))
})

test('declines with or without a reason', async () => {
  const api = fakeApi({ carerInvitations: async () => page(invitation()), answerInvitation: async () => invitation({ status: 'DECLINED' }) })
  show('/invitations', carer, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Decline' }))
  expect(api.answerInvitation).not.toHaveBeenCalled()
  await userEvent.click(screen.getByRole('button', { name: 'Decline invitation' }))
  expect(await screen.findByText('You declined the invitation.')).toBeTruthy()
  expect(api.answerInvitation).toHaveBeenLastCalledWith(invitation().id, 'DECLINE', undefined, expect.any(String))
  await userEvent.click(await screen.findByRole('button', { name: 'Decline' }))
  await userEvent.type(screen.getByRole('textbox'), 'On holiday')
  await userEvent.click(screen.getByRole('button', { name: 'Decline invitation' }))
  await waitFor(() => expect(api.answerInvitation).toHaveBeenLastCalledWith(invitation().id, 'DECLINE', 'On holiday', expect.any(String)))
})

test.each([
  ['a refusal', refused(409, { reasonCode: 'CARER_UNAVAILABLE_OVERLAP' }), 'You are already booked for another shift at that time.'],
  ['a changed shift', refused(409, { reasonCode: 'INVITATION_NOT_PENDING' }), 'The shift may have changed or been filled'],
  ['an unknown outcome', unknownOutcome(), "We don't know if that worked"],
])('never says booked after %s', async (_, error, text) => {
  const api = fakeApi({ carerInvitations: async () => page(invitation()) })
  api.answerInvitation.mockRejectedValue(error)
  show('/invitations', carer, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Accept shift' }))
  expect((await screen.findByRole('alert')).textContent).toContain(text)
  expect(screen.queryByText(/You're booked/)).toBeNull()
  expect(api.carerInvitations).toHaveBeenCalledTimes(2)
})

test('goes back to the first page when the last invitation on a page is answered', async () => {
  const api = fakeApi({ answerInvitation: async () => invitation({ status: 'DECLINED' }) })
  api.carerInvitations.mockImplementation(async (_, { page: number }) => ({ ...page(invitation()), page: number, totalPages: 2, first: number === 0, last: number === 1 }))
  show('/invitations', carer, api)
  await userEvent.click(await screen.findByRole('button', { name: 'Next' }))
  await screen.findByText('Page 2 of 2')
  await userEvent.click(screen.getByRole('button', { name: 'Accept shift' }))
  expect(await screen.findByText('Page 1 of 2')).toBeTruthy()
})

test.each([
  ['expired', invitation({ expiresAt: '2025-01-01T08:00:00Z' }), 'Expired'],
  ['withdrawn', invitation({ status: 'WITHDRAWN', responseReason: 'Shift covered' }), 'Reason: “Shift covered”'],
])('a %s invitation cannot be answered', async (_, closed, text) => {
  show('/invitations', carer, fakeApi({ carerInvitations: async () => page(closed) }))
  expect(await screen.findByText(text)).toBeTruthy()
  expect(screen.queryByRole('button', { name: /accept|decline/i })).toBeNull()
})

test('open shifts can be opened and narrowed by distance', async () => {
  const api = fakeApi({
    eligibleShifts: async () => page({ ...shift(), bookingId: SHIFT_ID, distanceMiles: null }),
  })
  show('/open-shifts', carer, api)
  expect(await screen.findByText(/Distance not known/)).toBeTruthy()
  expect(screen.queryByText("You're booked")).toBeNull()
  expect(screen.getByRole('link', { name: /See this shift/ }).getAttribute('href')).toBe(`/open-shifts/${SHIFT_ID}`)
  await userEvent.selectOptions(screen.getByLabelText('Distance'), '10')
  await waitFor(() => expect(api.eligibleShifts).toHaveBeenLastCalledWith(CARER_ID, { maxDistance: 10, sortByDistance: true, page: 0 }))
})

test("marks the carer's own booked shifts in the open shifts feed", async () => {
  show('/open-shifts', carer, fakeApi({
    eligibleShifts: async () => page({ ...shift({ status: 'BOOKED' }), bookingId: SHIFT_ID, distanceMiles: 1 }),
  }))
  expect(await screen.findByText("You're booked")).toBeTruthy()
})

test('explains the travel setting and why no shifts are shown', async () => {
  show('/open-shifts', carer, fakeApi({ eligibleShifts: async () => page(), carer: async () => profile }))
  expect(await screen.findByText(/more than 20 miles away are hidden/)).toBeTruthy()
  expect(await screen.findByText(/another grade than yours \(RN\)/)).toBeTruthy()
})

test('tells a suspended carer that the account is the reason', async () => {
  show('/open-shifts', carer, fakeApi({
    eligibleShifts: async () => page(), carer: async () => ({ ...profile, status: 'SUSPENDED' as const }),
  }))
  expect(await screen.findByText(/Your account is suspended/)).toBeTruthy()
  expect(screen.queryByText(/another grade/)).toBeNull()
})

test('submits hours for a finished shift', async () => {
  const booked = submittedShift({
    timesheetStatus: 'NONE', actualStartTime: null, actualEndTime: null, breakMinutes: null, workedHours: null, timesheetNotes: null, timesheetSubmittedAt: null,
  })
  const api = fakeApi({ bookings: async () => page(booked), submitHours: async () => submittedShift() })
  show('/my-shifts', carer, api)
  await userEvent.click(await screen.findByText('Submit my hours'))
  await userEvent.type(screen.getByLabelText('Break in minutes'), '30')
  await userEvent.click(screen.getByRole('button', { name: 'Submit hours' }))
  expect(await screen.findByText('Hours submitted. The manager will check them.')).toBeTruthy()
  expect(api.submitHours).toHaveBeenCalledWith(SHIFT_ID, {
    actualStartTime: '2025-07-10T07:00:00Z', actualEndTime: '2025-07-10T15:00:00Z', breakMinutes: 30, notes: undefined,
  })
  expect(screen.queryByRole('button', { name: "I can't work this shift" })).toBeNull()
})

test('gives up a future shift with a reason', async () => {
  const api = fakeApi({ bookings: async () => page(shift({ status: 'BOOKED', assignedCarerId: CARER_ID })), removeCarer: async () => undefined })
  show('/my-shifts', carer, api)
  await userEvent.click(await screen.findByRole('button', { name: "I can't work this shift" }))
  await userEvent.click(screen.getByRole('button', { name: 'Give up this shift' }))
  expect(api.removeCarer).not.toHaveBeenCalled()
  await userEvent.type(screen.getByRole('textbox'), 'Double booked')
  await userEvent.click(screen.getByRole('button', { name: 'Give up this shift' }))
  expect(await screen.findByText('You are no longer booked for that shift.')).toBeTruthy()
  expect(api.removeCarer).toHaveBeenCalledWith(SHIFT_ID, CARER_ID, 'Double booked', expect.any(String))
})

test('saves the travel distance and shows a refusal', async () => {
  const api = fakeApi({ carer: async () => profile })
  api.setTravelDistance.mockRejectedValue(refused(400, { title: 'Validation Failed', detail: 'Too far' }))
  show('/profile', carer, api)
  const distance = await screen.findByLabelText(/How far will you travel/)
  await userEvent.clear(distance)
  await userEvent.type(distance, '35')
  await userEvent.click(screen.getByRole('button', { name: 'Save' }))
  expect((await screen.findByRole('alert')).textContent).toContain('Too far')
  expect(api.setTravelDistance).toHaveBeenCalledWith(CARER_ID, 35)
})

test('a carer has no manager pages', async () => {
  show('/shifts/new', carer, fakeApi({ bookings: async () => page() }))
  expect(await screen.findByRole('heading', { name: 'My shifts' })).toBeTruthy()
})
