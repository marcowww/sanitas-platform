import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, test } from 'vitest'
import type { Carer } from '../api/types'
import { carer, CARER_ID, fakeApi, invitation, page, refused, shift, SHIFT_ID, show, submittedShift } from '../test/support'

const profile: Carer = {
  id: CARER_ID, firstName: 'Ada', lastName: 'Test', location: 'London', grade: 'RN', qualifications: ['BLS'], maxTravelDistance: 20, status: 'ACTIVE',
}

test('shows an invitation without offering answers the app cannot send yet', async () => {
  show('/invitations', carer, fakeApi({ carerInvitations: async () => page(invitation({ message: 'Can you help?' })) }))
  expect(await screen.findByText('“Can you help?”')).toBeTruthy()
  expect(screen.getByText(/can't accept or decline in the app yet/)).toBeTruthy()
  expect(screen.queryByRole('button', { name: /accept|decline/i })).toBeNull()
})

test('open shifts are view only and can be narrowed by distance', async () => {
  const api = fakeApi({
    eligibleShifts: async () => page({ ...shift(), bookingId: SHIFT_ID, distanceMiles: null }),
  })
  show('/open-shifts', carer, api)
  expect(await screen.findByText(/Distance not known/)).toBeTruthy()
  expect(screen.queryByText("You're booked")).toBeNull()
  expect(screen.getByText(/the care home invites or books you/)).toBeTruthy()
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
