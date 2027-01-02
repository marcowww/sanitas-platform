import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { ApiError } from '../api/http'
import type { Booking, ShiftRequest, ShiftRequestOptions } from '../api/types'
import { useApi, usePersona } from '../auth/session'
import { isOngoing, RequestBadge } from '../components/status'
import { ActionNotice, Load, Moment, pounds, readable, ShiftTime } from '../components/ui'
import { formatDay, formatRange } from '../lib/time'
import { type Action, useAction } from '../lib/useAction'
import { useLoad } from '../lib/useLoad'
import { describe, RequestProgress, REQUEST_REASONS, WithdrawButton } from './requests'

const isFilledOrCancelled = (request?: ShiftRequest) =>
  request?.closeReason === 'SHIFT_CANCELLED' || request?.closeReason === 'OTHER_CARER_CHOSEN'

export function OpenShift() {
  const api = useApi()
  const { carerId } = usePersona()
  const { id = '' } = useParams()
  const shift = useLoad(id, async () => {
    const [found, requests] = await Promise.all([
      Promise.all([api.booking(id), api.shiftRequestOptions(id)]).catch((error: unknown) => {
        // The service hides a shift from carers while someone else holds it, was invited or was booked.
        if (error instanceof ApiError && (error.status === 403 || error.status === 404)) return []
        throw error
      }),
      api.shiftRequests({ bookingId: id, page: 0, size: 1 }),
    ])
    const [booking, options] = found
    // Their newest request for this shift, also when it has ended: it explains what happened.
    return { booking, options, request: requests.content[0] }
  })
  const action = useAction(shift.reload)

  return (
    <>
      <p><Link to="/open-shifts">Back to open shifts</Link></p>
      <ActionNotice action={action} reasons={REQUEST_REASONS} />
      <Load from={shift}>
        {({ booking, options, request }) => {
          const ongoing = request && isOngoing(request)
          if (!booking || !options) {
            // The refusal above already says it
            return action.error?.problem.reasonCode === 'SHIFT_NOT_AVAILABLE_NOW' && !request ? null : (
              <div className="empty">
                {request && <RequestProgress request={request} onChange={shift.reload} />}
                {!isFilledOrCancelled(request) && <p>{REQUEST_REASONS.SHIFT_NOT_AVAILABLE_NOW}</p>}
              </div>
            )
          }
          return (
            <section className="card">
              <div className="card-head">
                <h1><ShiftTime start={booking.startTime} end={booking.endTime} /></h1>
                {ongoing && <RequestBadge request={request} />}
              </div>
              <dl className="facts">
                <div><dt>Where</dt><dd>{booking.location}</dd></div>
                <div><dt>Pay</dt><dd>{pounds(booking.hourlyRate)}</dd></div>
                <div><dt>Grade</dt><dd>{readable(booking.grade)}</dd></div>
                <div><dt>Qualifications</dt><dd>{booking.requiredQualifications?.map(readable).join(', ') || 'None asked for'}</dd></div>
              </dl>
              {booking.specialRequirements && <p>{booking.specialRequirements}</p>}
              {request && !ongoing && !action.success && booking.assignedCarerId !== carerId && (
                <div className="message"><RequestProgress request={request} onChange={shift.reload} /></div>
              )}
              {booking.assignedCarerId === carerId ? (
                <p>You're booked for this shift. <Link to="/my-shifts">See my shifts</Link></p>
              ) : ongoing ? (
                <>
                  <RequestProgress request={request} onChange={shift.reload} />
                  <div className="card-actions"><WithdrawButton request={request} action={action} /></div>
                </>
              ) : options.canRequest ? (
                <Take booking={booking} options={options} action={action} loading={shift.loading} onCheck={shift.reload} />
              ) : options.reasonCode === 'REQUEST_LIMIT_REACHED' ? (
                <WaitingElsewhere />
              ) : (
                <p className="notice">
                  {REQUEST_REASONS[options.reasonCode ?? ''] ?? "You can't take this shift right now."}{' '}
                  {(!options.reasonCode || options.reasonCode === 'TRY_AGAIN_SHORTLY') && (
                    <button type="button" className="link" onClick={shift.reload}>Check again</button>
                  )}
                </p>
              )}
            </section>
          )
        }}
      </Load>
    </>
  )
}

function Take({ booking, options, action, loading, onCheck }: {
  booking: Booking
  options: ShiftRequestOptions
  action: Action
  loading: boolean
  onCheck: () => void
}) {
  const api = useApi()
  // What was on screen when the carer pressed the button. If it changes, they look again before they confirm.
  const [checked, setChecked] = useState<string>()
  const current = `${booking.termsVersion}:${options.way}`
  const hold = options.way === 'HOLD'
  if (checked !== current) {
    return (
      <>
        {checked && action.error?.problem.reasonCode !== 'SHIFT_TERMS_CHANGED' && (
          <p className="notice" role="status">This shift has just changed. Check the details above before you go on.</p>
        )}
        <div className="card-actions">
          <button
            type="button" className="primary"
            onClick={() => {
              setChecked(current)
              onCheck() // The page may have been open for a while
            }}
          >
            {hold ? 'Take this shift' : 'Apply for this shift'}
          </button>
        </div>
      </>
    )
  }
  return (
    <div className="notice stack">
      <p><strong>{formatDay(booking.startTime)}, {formatRange(booking.startTime, booking.endTime)}</strong><br />{booking.location} · {pounds(booking.hourlyRate)}</p>
      <p>
        {hold ? 'The shift is held for you while the care home decides.' : 'Other carers can apply too, and the care home chooses one.'}
        {options.answerBy && <> It has until <Moment at={options.answerBy} /> to answer.</>} You're not booked until it accepts.
      </p>
      <div className="buttons">
        <button
          type="button" className="primary" disabled={action.busy || loading}
          onClick={() => void action.run(
            `take:${booking.id}:${booking.termsVersion}`, (key) => api.takeShift(booking.id, booking.termsVersion, key), describe,
          )}
        >
          {hold ? 'Yes, ask for this shift' : 'Yes, apply'}
        </button>
        <button type="button" onClick={() => setChecked(undefined)}>Back</button>
      </div>
    </div>
  )
}

/** Names the shift they are waiting for. If it can't be loaded, the general explanation stays. */
function WaitingElsewhere() {
  const api = useApi()
  const { data } = useLoad('waiting', () => api.shiftRequests({ state: 'WAITING', page: 0 }))
  const only = data?.totalElements === 1 ? data.content[0] : undefined
  return (
    <p className="notice">
      {only ? `You're waiting for an answer on your shift on ${formatDay(only.startTime)}. Withdraw that request to take this one.`
        : REQUEST_REASONS.REQUEST_LIMIT_REACHED}{' '}
      <Link to="/my-shifts/requests">See my requests</Link>
    </p>
  )
}
