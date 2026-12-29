import type { Booking } from '../api/types'
import { hours, Moment } from './ui'

export function HoursSummary({ booking }: { booking: Booking }) {
  if (booking.timesheetStatus === 'NONE' || !booking.actualStartTime || !booking.actualEndTime) {
    return <p className="quiet">No hours recorded.</p>
  }
  return (
    <dl className="facts">
      {booking.workedHours !== null && (
        <div>
          <dt>{booking.timesheetStatus === 'CONFIRMED' ? 'Approved hours' : 'Submitted hours'}</dt>
          <dd className="big">{hours(booking.workedHours)}</dd>
        </div>
      )}
      <div><dt>Started</dt><dd><Moment at={booking.actualStartTime} /></dd></div>
      <div><dt>Finished</dt><dd><Moment at={booking.actualEndTime} /></dd></div>
      <div><dt>Break</dt><dd>{booking.breakMinutes} minutes</dd></div>
      {booking.timesheetNotes && <div><dt>Notes</dt><dd>{booking.timesheetNotes}</dd></div>}
      {booking.timesheetAdjustmentReason && (
        <div><dt>Changed by the manager</dt><dd>{booking.timesheetAdjustmentReason}</dd></div>
      )}
    </dl>
  )
}
