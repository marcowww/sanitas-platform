import { render } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { type Mock, vi } from 'vitest'
import type { Api } from '../api/endpoints'
import { ApiError, type Problem } from '../api/http'
import type { Booking, Invitation, Page, ShiftRequest, ShiftRequestOptions } from '../api/types'
import { App } from '../App'
import { type Persona, SessionProvider } from '../auth/session'

export const CARER_ID = 'c0000000-0000-4000-8000-000000000001'
export const FACILITY_ID = 'f0000000-0000-4000-8000-000000000001'
export const SHIFT_ID = 'b0000000-0000-4000-8000-000000000001'
const ORGANISATION_ID = 'a0000000-0000-4000-8000-000000000001'

export const manager: Persona = {
  role: 'FACILITY_MANAGER', name: 'Manager, facility 1', subject: 'web-manager', organisationId: ORGANISATION_ID, facilityIds: [FACILITY_ID],
}
export const carer: Persona = {
  role: 'CARER', name: 'Test Carer', subject: 'web-carer', organisationId: ORGANISATION_ID, facilityIds: [], carerId: CARER_ID,
}

export const page = <T,>(...content: T[]): Page<T> => ({
  content, page: 0, size: 20, totalElements: content.length, totalPages: content.length ? 1 : 0, first: true, last: true,
})

export const shift = (changes: Partial<Booking> = {}): Booking => ({
  id: SHIFT_ID, facilityId: FACILITY_ID, shift: 'DAY', startTime: '2099-01-10T08:00:00Z', endTime: '2099-01-10T16:00:00Z',
  grade: 'RN', hourlyRate: 24.5, location: 'Synthetic Home', specialRequirements: null, requiredQualifications: ['BLS'],
  assignedCarerId: null, status: 'OPEN', timesheetStatus: 'NONE', actualStartTime: null, actualEndTime: null,
  breakMinutes: null, workedHours: null, timesheetNotes: null, timesheetAdjustmentReason: null,
  timesheetSubmittedAt: null, timesheetConfirmedAt: null, termsVersion: 3, ...changes,
})

/** A past shift whose carer sent in hours with seconds, which a datetime-local input cannot show. */
export const submittedShift = (changes: Partial<Booking> = {}) => shift({
  startTime: '2025-07-10T07:00:00Z', endTime: '2025-07-10T15:00:00Z', assignedCarerId: CARER_ID, status: 'BOOKED',
  timesheetStatus: 'SUBMITTED', actualStartTime: '2025-07-10T07:00:12Z', actualEndTime: '2025-07-10T15:05:00Z',
  breakMinutes: 30, workedHours: 7.58, timesheetNotes: 'Late handover', timesheetSubmittedAt: '2025-07-10T15:06:00Z', ...changes,
})

export const invitation = (changes: Partial<Invitation> = {}): Invitation => ({
  id: 'd0000000-0000-4000-8000-000000000001', bookingId: SHIFT_ID, carerId: CARER_ID, status: 'PENDING', message: null,
  softExclusionReasons: [], expiresAt: '2099-01-09T08:00:00Z', createdAt: '2099-01-08T08:00:00Z', responseReason: null,
  offeredHourlyRate: 24.5, shiftStartTime: '2099-01-10T08:00:00Z', shiftEndTime: '2099-01-10T16:00:00Z',
  shiftLocation: 'Synthetic Home', ...changes,
})

export const shiftRequest = (changes: Partial<ShiftRequest> = {}): ShiftRequest => ({
  id: 'e0000000-0000-4000-8000-000000000001', bookingId: SHIFT_ID, carerId: CARER_ID, way: 'HOLD', state: 'WAITING',
  askedAt: '2099-01-08T08:00:00Z', deadline: '2099-01-08T20:00:00Z', beingReserved: false,
  startTime: '2099-01-10T08:00:00Z', endTime: '2099-01-10T16:00:00Z', grade: 'RN', hourlyRate: 24.5,
  location: 'Synthetic Home', endedAt: null, declineReason: null, closeReason: null, ...changes,
})

export const options = (changes: Partial<ShiftRequestOptions> = {}): ShiftRequestOptions => ({
  canRequest: true, reasonCode: null, way: 'HOLD', answerBy: '2099-01-08T20:00:00Z', ...changes,
})

export const refused = (status: number, problem: Problem = {}) => new ApiError(status, problem, false, true)
export const unknownOutcome = () => new ApiError(500, { outcome: 'UNKNOWN', correlationId: 'corr-1' }, true, true)
export const noAnswer = () => new ApiError(0, { title: 'No answer from the server' }, true, false)

type FakeApi = { [Name in keyof Api]: Mock<Api[Name]> }

/** Every endpoint fails unless the test sets it, so an unexpected call shows up as an error. */
export function fakeApi(answers: Partial<Api> = {}) {
  const names: (keyof Api)[] = [
    'bookings', 'booking', 'createBooking', 'submitHours', 'approveHours', 'assignCarer', 'removeCarer', 'cancelBooking',
    'carer', 'carers', 'setTravelDistance', 'carerName', 'eligibleCarers', 'eligibleShifts', 'invite', 'shiftInvitations',
    'carerInvitations', 'answerInvitation', 'withdrawInvitation', 'shiftSettings', 'saveShiftSettings',
    'takeShift', 'withdrawRequest', 'acceptRequest', 'declineRequest', 'shiftRequests', 'shiftRequestOptions',
  ]
  return Object.fromEntries(
    names.map((name) => [name, vi.fn((answers[name] ?? (() => Promise.reject(refused(500, { title: `Unexpected ${name}` })))) as never)]),
  ) as unknown as FakeApi
}

export function show(path: string, persona: Persona, api: FakeApi) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <SessionProvider api={api} persona={persona}><App /></SessionProvider>
    </MemoryRouter>,
  )
}
