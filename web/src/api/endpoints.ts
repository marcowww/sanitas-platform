import type { Request } from './http'
import type {
  Booking,
  BookingStatus,
  Carer,
  EligibleCarer,
  EligibleShift,
  Invitation,
  InvitationStatus,
  NewBooking,
  Page,
  ShiftRequest,
  ShiftRequestOptions,
  ShiftRequestResult,
  ShiftRequestState,
  ShiftRules,
  ShiftSettings,
  WorkedHours,
} from './types'

export type Api = ReturnType<typeof createApi>

const ORCHESTRATION = '/api/booking-orchestration'

export function createApi(request: Request) {
  const names = new Map<string, Promise<string>>()

  const carer = (carerId: string) => request<Carer>('GET', `/api/carers/${carerId}`)

  return {
    bookings: (query: { status?: BookingStatus; assignedToMe?: boolean; page: number; size?: number }) =>
      request<Page<Booking>>('GET', '/api/bookings', { query }),
    booking: (id: string) => request<Booking>('GET', `/api/bookings/${id}`),
    createBooking: (body: NewBooking) => request<Booking>('POST', '/api/bookings', { body }),
    submitHours: (id: string, body: WorkedHours) =>
      request<Booking>('POST', `/api/bookings/${id}/worked-hours`, { body }),
    approveHours: (id: string, body: WorkedHours & { adjustmentReason?: string }) =>
      request<Booking>('POST', `/api/bookings/${id}/complete`, { body }),

    // Through the orchestrator, never booking-service directly: it also holds or releases the carer's time.
    assignCarer: (bookingId: string, carerId: string, idempotencyKey: string) =>
      request<unknown>('POST', `${ORCHESTRATION}/assign-carer`, { body: { bookingId, carerId }, idempotencyKey }),
    removeCarer: (bookingId: string, carerId: string, pulloutReason: string, idempotencyKey: string) =>
      request<unknown>('POST', `${ORCHESTRATION}/remove-carer`, {
        body: { bookingId, carerId, pulloutReason },
        idempotencyKey,
      }),
    cancelBooking: (bookingId: string, cancellationReason: string) =>
      request<unknown>('POST', `${ORCHESTRATION}/cancel-booking`, { body: { bookingId, cancellationReason } }),

    /** `termsVersion` is the one of the shift on screen, so nobody asks for terms they didn't see. */
    takeShift: (bookingId: string, termsVersion: number, idempotencyKey: string) =>
      request<ShiftRequestResult>('POST', `${ORCHESTRATION}/shift-requests`, { body: { bookingId, termsVersion }, idempotencyKey }),
    withdrawRequest: (id: string) =>
      request<ShiftRequestResult>('POST', `${ORCHESTRATION}/shift-requests/${id}/withdraw`),
    /** Books the carer. */
    acceptRequest: (id: string) =>
      request<ShiftRequestResult>('POST', `${ORCHESTRATION}/shift-requests/${id}/accept`),
    declineRequest: (id: string, reason?: string) =>
      request<ShiftRequestResult>('POST', `${ORCHESTRATION}/shift-requests/${id}/decline`, { body: { reason } }),
    /** A carer's own requests, or those of a manager's care homes, newest first. */
    shiftRequests: (query: { bookingId?: string; state?: ShiftRequestState; page: number; size?: number }) =>
      request<Page<ShiftRequest>>('GET', '/api/shift-requests', { query }),
    shiftRequestOptions: (bookingId: string) =>
      request<ShiftRequestOptions>('GET', '/api/shift-requests/options', { query: { bookingId } }),

    /** Without `facilityId`: the organisation's defaults. */
    shiftSettings: (facilityId?: string) =>
      request<ShiftSettings>('GET', '/api/shift-settings', { query: { facilityId } }),
    /** Replaces every value. One that is left out is inherited from then on. */
    saveShiftSettings: (facilityId: string | undefined, body: Partial<ShiftRules> & { version?: number }) =>
      request<ShiftSettings>('PUT', '/api/shift-settings', { query: { facilityId }, body }),

    carer,
    carers: (page: number, size = 20) => request<Page<Carer>>('GET', '/api/carers', { query: { page, size } }),
    setTravelDistance: (carerId: string, maxTravelDistance: number) =>
      request<Carer>('PUT', `/api/carers/${carerId}`, { body: { updates: { maxTravelDistance } } }),
    carerName: (carerId: string) => {
      let name = names.get(carerId)
      if (!name) {
        name = carer(carerId).then((found) => `${found.firstName} ${found.lastName}`)
        name.catch(() => names.delete(carerId))
        names.set(carerId, name)
      }
      return name
    },

    eligibleCarers: (bookingId: string, page: number) =>
      request<Page<EligibleCarer>>('GET', `/api/read/shift/${bookingId}/eligible-carers`, {
        query: { sortByDistance: true, page },
      }),
    eligibleShifts: (carerId: string, query: { maxDistance?: number; sortByDistance: boolean; page: number }) =>
      request<Page<EligibleShift>>('GET', `/api/read/carer/${carerId}/eligible-shifts`, { query }),

    /** `declineWaiting` declines the waiting carers in the same step. They can ask again if the shift reopens. */
    invite: (
      body: { bookingId: string; carerId: string; message?: string; expiresAt?: string; declineWaiting?: boolean },
      idempotencyKey: string,
    ) => request<Invitation>('POST', '/api/invitations', { body, idempotencyKey }),
    answerInvitation: (id: string, decision: 'ACCEPT' | 'DECLINE', reason: string | undefined, idempotencyKey: string) =>
      request<Invitation>('POST', `/api/invitations/${id}/respond`, { body: { decision, reason }, idempotencyKey }),
    withdrawInvitation: (id: string, reason: string | undefined, idempotencyKey: string) =>
      request<Invitation>('POST', `/api/invitations/${id}/withdraw`, { body: { reason }, idempotencyKey }),
    shiftInvitations: (bookingId: string, page: number) =>
      request<Page<Invitation>>('GET', `/api/invitations/shift/${bookingId}`, { query: { page } }),
    carerInvitations: (carerId: string, query: { status?: InvitationStatus; page: number }) =>
      request<Page<Invitation>>('GET', `/api/invitations/carer/${carerId}`, { query }),
  }
}
