import { type FormEvent, useState } from 'react'
import type { Booking, WorkedHours } from '../api/types'
import { fromInput, timeZoneName, toInput } from '../lib/time'

/**
 * Submitting hours (carer) or approving them (manager). When approving a submission, changed values need a
 * reason. All values are always sent, so a resubmission in the meantime is refused, not silently approved.
 */
export function HoursForm({ booking, mode, busy, onSubmit }: {
  booking: Booking
  mode: 'submit' | 'approve'
  busy: boolean
  onSubmit: (hours: WorkedHours & { adjustmentReason?: string }) => void
}) {
  const start = booking.actualStartTime ?? booking.startTime
  const end = booking.actualEndTime ?? booking.endTime
  const [startInput, setStart] = useState(toInput(start))
  const [endInput, setEnd] = useState(toInput(end))
  const [breakInput, setBreak] = useState(booking.breakMinutes === null ? '' : String(booking.breakMinutes))
  const [notes, setNotes] = useState(booking.timesheetNotes ?? '')
  const [reason, setReason] = useState('')

  const reviewing = mode === 'approve' && booking.timesheetStatus === 'SUBMITTED'
  const changed =
    reviewing &&
    (startInput !== toInput(start) || endInput !== toInput(end) || breakInput !== String(booking.breakMinutes))
  const backwards = startInput !== '' && endInput !== '' && endInput <= startInput

  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (backwards) return
    onSubmit({
      actualStartTime: fromInput(startInput, start),
      actualEndTime: fromInput(endInput, end),
      breakMinutes: Number(breakInput),
      notes: (reviewing ? booking.timesheetNotes : notes.trim()) || undefined,
      ...(changed ? { adjustmentReason: reason.trim() } : {}),
    })
  }

  return (
    <form className="stack" onSubmit={submit}>
      <div className="field-row">
        <label>
          Started
          <input type="datetime-local" required value={startInput} onChange={(e) => setStart(e.target.value)} />
        </label>
        <label>
          Finished
          <input type="datetime-local" required value={endInput} onChange={(e) => setEnd(e.target.value)} />
        </label>
        <label>
          Break in minutes
          <input
            type="number" inputMode="numeric" required min={0} step={1}
            value={breakInput} onChange={(e) => setBreak(e.target.value)}
          />
        </label>
      </div>
      <p className="quiet">Times are in {timeZoneName()}.</p>
      {backwards && <p className="field-error" role="alert">The finish must be after the start.</p>}
      {!reviewing && (
        <label>
          Notes (optional, no personal details)
          <textarea maxLength={500} rows={2} value={notes} onChange={(e) => setNotes(e.target.value)} />
        </label>
      )}
      {changed && (
        <label>
          Why are you changing the submitted hours?
          <input required maxLength={500} pattern=".*\S.*" value={reason} onChange={(e) => setReason(e.target.value)} />
        </label>
      )}
      <div className="buttons">
        <button type="submit" className="primary" disabled={busy}>
          {mode === 'submit' ? 'Submit hours' : changed ? 'Approve changed hours' : 'Approve hours'}
        </button>
      </div>
    </form>
  )
}
