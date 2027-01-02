// Mirrors the service DTOs. Instants are UTC ISO-8601 strings.

export type Role = 'ORG_ADMIN' | 'FACILITY_MANAGER' | 'CARER'
export type BookingStatus = 'OPEN' | 'HELD' | 'BOOKED' | 'COMPLETED' | 'CANCELLED'
export type TimesheetStatus = 'NONE' | 'SUBMITTED' | 'CONFIRMED'
export type InvitationStatus = 'PENDING' | 'ACCEPTED' | 'DECLINED' | 'EXPIRED' | 'WITHDRAWN' | 'SUPERSEDED'

export interface Page<T> {
  content: T[]
  page: number
  size: number
  totalElements: number
  totalPages: number
  first: boolean
  last: boolean
}

export interface Booking {
  id: string
  facilityId: string
  shift: string
  startTime: string
  endTime: string
  grade: string
  hourlyRate: number
  location: string
  specialRequirements: string | null
  requiredQualifications: string[] | null
  assignedCarerId: string | null
  status: BookingStatus
  timesheetStatus: TimesheetStatus
  actualStartTime: string | null
  actualEndTime: string | null
  breakMinutes: number | null
  workedHours: number | null
  timesheetNotes: string | null
  timesheetAdjustmentReason: string | null
  timesheetSubmittedAt: string | null
  timesheetConfirmedAt: string | null
  /** Goes up when the time, place, role, qualifications, shift type or pay change. */
  termsVersion: number
}

export interface NewBooking {
  facilityId: string
  shift: string
  startTime: string
  endTime: string
  grade: string
  hourlyRate: number
  location: string
  latitude?: number
  longitude?: number
  specialRequirements?: string
  requiredQualifications: string[]
}

export interface WorkedHours {
  actualStartTime: string
  actualEndTime: string
  breakMinutes: number
  notes?: string
}

export interface Carer {
  id: string
  firstName: string
  lastName: string
  location: string
  grade: string
  qualifications: string[]
  maxTravelDistance: number | null
  status: 'ACTIVE' | 'INACTIVE' | 'SUSPENDED'
}

export interface EligibleCarer {
  carerId: string
  firstName: string
  lastName: string
  location: string
  grade: string
  qualifications: string[]
  distanceMiles: number | null
}

export interface EligibleShift {
  bookingId: string
  shift: string
  startTime: string
  endTime: string
  grade: string
  hourlyRate: number
  location: string
  specialRequirements: string | null
  requiredQualifications: string[] | null
  /** The feed also holds the carer's own BOOKED shifts. */
  status: BookingStatus
  distanceMiles: number | null
}

export interface Invitation {
  id: string
  bookingId: string
  carerId: string
  status: InvitationStatus
  message: string | null
  softExclusionReasons: string[]
  expiresAt: string
  createdAt: string
  responseReason: string | null
  offeredHourlyRate: number | null
  shiftStartTime: string | null
  shiftEndTime: string | null
  shiftLocation: string | null
}

export type ShiftRequestState = 'WAITING' | 'CHOSEN' | 'ACCEPTED' | 'DECLINED' | 'WITHDRAWN' | 'EXPIRED' | 'CLOSED'
export type ShiftRequestCloseReason =
  'OTHER_CARER_CHOSEN' | 'TERMS_CHANGED' | 'SHIFT_CANCELLED' | 'NOT_ELIGIBLE' | 'NOT_AVAILABLE' | 'INTERRUPTED'

/** What is certain after every change, also when the service couldn't read the whole request afterwards. */
export interface ShiftRequestResult {
  id: string
  bookingId: string
  carerId: string
  way: 'HOLD' | 'APPLY'
  state: ShiftRequestState
  deadline: string
  startTime: string
  endTime: string
  /** The carer's time isn't reserved yet, so the shift isn't held for them yet. */
  beingReserved: boolean
}

/** A carer's request for a shift, with the shift as it was when they asked. */
export interface ShiftRequest extends ShiftRequestResult {
  askedAt: string
  grade: string
  hourlyRate: number
  location: string
  endedAt: string | null
  declineReason: string | null
  closeReason: ShiftRequestCloseReason | null
  /** Managers only. */
  declinedToInvite?: boolean
}

/** Advice for the signed-in carer. The services check again when they ask. */
export interface ShiftRequestOptions {
  canRequest: boolean
  reasonCode: string | null
  way: 'HOLD' | 'APPLY' | null
  answerBy: string | null
}

export type WayOfTakingShifts = 'HOLD' | 'APPLY' | 'OFF'

export interface ShiftRules {
  way: WayOfTakingShifts
  holdMinutes: number
  shortNoticeHoldMinutes: number
  applicationMinutes: number
  latestMinutesBeforeStart: number
  maxApplicantsPerShift: number
  maxWaitingPerCarer: number
}

export interface ShiftSettings {
  /** Null for the organisation's defaults. */
  facilityId: string | null
  /** Sent back when saving. Null when nothing was saved at this level yet. */
  version: number | null
  /** What is set at this level. Null is inherited. */
  own: { [Name in keyof ShiftRules]: ShiftRules[Name] | null }
  inherited: ShiftRules
  effective: ShiftRules
  updatedAt: string | null
}
