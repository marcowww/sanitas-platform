import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { ApiError } from '../api/http'
import type { Booking, WorkedHours } from '../api/types'
import { useApi } from '../auth/session'
import { HoursForm } from '../components/HoursForm'
import { HoursSummary } from '../components/HoursSummary'
import { ShiftStatus } from '../components/status'
import { ActionNotice, CarerName, Load, pounds, readable, ReasonForm, ShiftTime } from '../components/ui'
import { isPast } from '../lib/time'
import { type Action, useAction } from '../lib/useAction'
import { useLoad } from '../lib/useLoad'
import { Candidates } from './Candidates'
import { ANSWER_REASONS, ShiftRequests, waitingRequests } from './ShiftRequests'
import { ShiftInvitations } from './ShiftInvitations'

export function ShiftDetail() {
  const { id = '' } = useParams()
  return <Shift key={id} id={id} />
}

function Shift({ id }: { id: string }) {
  const api = useApi()
  const shift = useLoad(id, () => api.booking(id))
  const [invitationPage, setInvitationPage] = useState(0)
  const invitations = useLoad(`${id}:${invitationPage}`, () => api.shiftInvitations(id, invitationPage))
  const requests = useLoad(id, () => waitingRequests(api, id))
  const [endedPage, setEndedPage] = useState(0)
  const ended = useLoad(`${id}:${endedPage}`, () => api.shiftRequests({ bookingId: id, page: endedPage }))
  const reloadRequests = () => {
    shift.reload()
    requests.reload()
    ended.reload()
  }
  const action = useAction(() => {
    reloadRequests()
    invitations.reload()
  })

  return (
    <>
      <p><Link to="/shifts">← All shifts</Link></p>
      <ActionNotice action={action} reasons={ANSWER_REASONS} />
      <Load from={shift} missing={<p className="empty">This shift doesn't exist.</p>}>
        {(booking) => (
          <>
            <header className="page-head">
              <h1><ShiftTime start={booking.startTime} end={booking.endTime} /></h1>
              <ShiftStatus booking={booking} />
            </header>
            <section className="card">
              <dl className="facts">
                <div><dt>Role</dt><dd>{readable(booking.grade)}</dd></div>
                <div><dt>Where</dt><dd>{booking.location}</dd></div>
                <div><dt>Rate</dt><dd>{pounds(booking.hourlyRate)}</dd></div>
                <div>
                  <dt>Qualifications</dt>
                  <dd>{booking.requiredQualifications?.map(readable).join(', ') || 'None required'}</dd>
                </div>
                {booking.specialRequirements && <div><dt>Also</dt><dd>{booking.specialRequirements}</dd></div>}
              </dl>
              {(booking.status === 'OPEN' || booking.status === 'HELD') && (
                <div className="card-actions"><CancelShift booking={booking} action={action} /></div>
              )}
            </section>
            {booking.assignedCarerId && <Assigned booking={booking} carerId={booking.assignedCarerId} action={action} />}
            {booking.status === 'CANCELLED' && <Cancelled booking={booking} action={action} />}
            <ShiftRequests booking={booking} waiting={requests} ended={ended} onPage={setEndedPage} action={action} onChange={reloadRequests} />
            {(booking.status === 'OPEN' || booking.status === 'HELD') && (isPast(booking.endTime)
              ? <p className="empty">This shift has ended without a carer, so nobody can be found for it any more.</p>
              : <Candidates booking={booking} waiting={requests.data?.map((request) => request.carerId) ?? []} action={action} />)}
            <ShiftInvitations from={invitations} onPage={setInvitationPage} shiftClosed={booking.status !== 'OPEN' && booking.status !== 'HELD'} action={action} />
          </>
        )}
      </Load>
    </>
  )
}

function CancelShift({ booking, action }: { booking: Booking; action: Action }) {
  const api = useApi()
  return (
    <ReasonForm
      label="Cancel shift" prompt="Why is the shift cancelled?" confirm="Cancel this shift" danger busy={action.busy}
      onSubmit={(reason) => action.run(`cancel:${reason}`, () => api.cancelBooking(booking.id, reason), 'Shift cancelled.')}
    />
  )
}

function Assigned({ booking, carerId, action }: { booking: Booking; carerId: string; action: Action }) {
  const api = useApi()
  const booked = booking.status === 'BOOKED'
  const approve = async (body: WorkedHours & { adjustmentReason?: string }) => {
    try {
      await api.approveHours(booking.id, body)
    } catch (error) {
      // The service asks for a reason when the hours differ from the latest submission. None was changed here,
      // so a newer submission has replaced the one on screen.
      const differs = error instanceof ApiError && error.status === 400 && error.problem.detail?.includes('adjustmentReason')
      if (differs && booking.timesheetStatus === 'SUBMITTED' && !body.adjustmentReason) {
        const { correlationId } = error.problem
        throw new ApiError(400, { title: 'Nothing was approved', detail: 'The carer has corrected these hours since you opened this page. Check the new hours below.', correlationId }, false, true)
      }
      throw error
    }
  }
  return (
    <section className="card">
      <h2><CarerName id={carerId} /></h2>
      {booking.timesheetStatus !== 'NONE' && <HoursSummary booking={booking} />}
      {booked && booking.timesheetStatus === 'NONE' && (
        <>
          <p className="quiet">
            {isPast(booking.startTime) ? 'The carer has not submitted hours yet.' : 'Hours can be approved after the shift.'}
          </p>
          <div className="card-actions">
            <ReasonForm
              label="Remove carer" prompt="Why are you removing this carer?" confirm="Remove and reopen shift" danger busy={action.busy}
              onSubmit={(reason) =>
                action.run(`remove:${carerId}:${reason}`, (key) => api.removeCarer(booking.id, carerId, reason, key), 'Carer removed. The shift is open again.')
              }
            />
            <CancelShift booking={booking} action={action} />
          </div>
        </>
      )}
      {booked && isPast(booking.startTime) && (
        <details open={booking.timesheetStatus === 'SUBMITTED'}>
          <summary>{booking.timesheetStatus === 'SUBMITTED' ? 'Approve these hours' : 'Enter and approve hours for the carer'}</summary>
          <HoursForm
            key={booking.timesheetSubmittedAt} booking={booking} mode="approve" busy={action.busy}
            onSubmit={(body) =>
              void action.run(`approve:${JSON.stringify(body)}`, () => approve(body), 'Hours approved. The shift is complete.')
            }
          />
        </details>
      )}
    </section>
  )
}

/** Cancelling can succeed while freeing the carer's time fails. Repeating it only finishes the second part. */
function Cancelled({ booking, action }: { booking: Booking; action: Action }) {
  const api = useApi()
  return (
    <section className="card">
      <p>If the carer who was booked still shows as busy at this time, free their time here.</p>
      <div className="buttons">
        <button
          type="button" disabled={action.busy}
          onClick={() => void action.run('release', () => api.cancelBooking(booking.id, 'Release after cancellation'), "The carer's time is free.")}
        >
          Free the carer's time
        </button>
      </div>
    </section>
  )
}
