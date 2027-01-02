import type { Booking, Invitation, InvitationStatus, ShiftRequest, ShiftRequestResult } from '../api/types'
import { isPast } from '../lib/time'
import { Badge } from './ui'

export function ShiftStatus({ booking }: { booking: Booking }) {
  switch (booking.status) {
    case 'OPEN': return isPast(booking.endTime) ? <Badge tone="off">Ended unfilled</Badge> : <Badge tone="open">Open</Badge>
    case 'HELD': return <Badge tone="attention">Held for a carer</Badge>
    case 'BOOKED':
      return booking.timesheetStatus === 'SUBMITTED'
        ? <Badge tone="attention">Hours to approve</Badge>
        : <Badge tone="booked">Booked</Badge>
    case 'COMPLETED': return <Badge tone="done">Completed</Badge>
    case 'CANCELLED': return <Badge tone="off">Cancelled</Badge>
  }
}

const INVITATION: Record<InvitationStatus, [Parameters<typeof Badge>[0]['tone'], string]> = {
  PENDING: ['attention', 'Waiting for an answer'],
  ACCEPTED: ['booked', 'Accepted'],
  DECLINED: ['off', 'Declined'],
  EXPIRED: ['off', 'Expired'],
  WITHDRAWN: ['off', 'Withdrawn'],
  SUPERSEDED: ['off', 'Shift filled by someone else'],
}

export const isWaiting = (invitation: Invitation) => invitation.status === 'PENDING' && !isPast(invitation.expiresAt)

export function InvitationBadge({ invitation, shiftClosed }: { invitation: Invitation; shiftClosed?: boolean }) {
  // The service marks an overdue invitation EXPIRED only later, so say what the expiry time already tells us.
  const overdue = invitation.status === 'PENDING' && !isWaiting(invitation)
  if (isWaiting(invitation) && shiftClosed) return <Badge tone="off">No longer needed</Badge>
  const [tone, text] = INVITATION[overdue ? 'EXPIRED' : invitation.status]
  return <Badge tone={tone}>{text}</Badge>
}

export const isOngoing = (request: ShiftRequestResult) => request.state === 'WAITING' || request.state === 'CHOSEN'

export function RequestBadge({ request }: { request: ShiftRequest }) {
  switch (request.state) {
    case 'ACCEPTED': return <Badge tone="booked">Accepted</Badge>
    case 'DECLINED': return <Badge tone="off">Declined</Badge>
    case 'WITHDRAWN': return <Badge tone="off">Withdrawn</Badge>
    case 'EXPIRED': return <Badge tone="off">Not answered</Badge>
    case 'CLOSED': return <Badge tone="off">Closed</Badge>
    default: return <Badge tone="attention">{request.state === 'WAITING' && request.beingReserved ? 'Not held yet' : 'Waiting for an answer'}</Badge>
  }
}
