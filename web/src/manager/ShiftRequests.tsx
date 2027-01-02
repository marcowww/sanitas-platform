import type { Api } from '../api/endpoints'
import type { Booking, Page, ShiftRequest, ShiftRequestCloseReason, ShiftRequestResult } from '../api/types'
import { useApi } from '../auth/session'
import { isOngoing, RequestBadge } from '../components/status'
import { CarerName, Load, Moment, Pager, readable, ReasonForm, TimeLeft } from '../components/ui'
import type { Action } from '../lib/useAction'
import { type Loaded, useLoad } from '../lib/useLoad'

/** Every one of them, because the service lists the newest first and the oldest are the most urgent. */
async function allIn(api: Api, state: 'WAITING' | 'CHOSEN', bookingId?: string) {
  const found: ShiftRequest[] = []
  for (let page = 0, pages = 1; page < pages; page++) {
    const result = await api.shiftRequests({ bookingId, state, page, size: 100 })
    found.push(...result.content)
    pages = result.totalPages
  }
  return found
}

/** Who asked first comes first. */
export async function waitingRequests(api: Api, bookingId?: string) {
  const found = await Promise.all([allIn(api, 'WAITING', bookingId), allIn(api, 'CHOSEN', bookingId)])
  // Requests can move to another page or state between two answers, so the same one can come back twice.
  const each = new Map(found.flat().map((request) => [request.id, request]))
  return [...each.values()].sort((a, b) => Date.parse(a.askedAt) - Date.parse(b.askedAt))
}

export const ANSWER_REASONS = {
  REQUEST_NOT_WAITING: 'This request was already answered, or the carer withdrew it. The page shows what happened.',
  REQUEST_EXPIRED: 'The time to answer was up, so the request has ended. You can still invite this carer.',
  CARER_NOT_ELIGIBLE: 'This carer does not meet the requirements for this shift, so nobody was booked or invited.',
}

const CLOSED: Record<ShiftRequestCloseReason, string> = {
  OTHER_CARER_CHOSEN: 'Another carer was chosen.',
  TERMS_CHANGED: 'Closed because the shift changed. They can ask again.',
  SHIFT_CANCELLED: 'Closed because the shift was cancelled.',
  NOT_ELIGIBLE: 'They did not meet the requirements for this shift.',
  NOT_AVAILABLE: 'They already had a shift at that time.',
  INTERRUPTED: 'Something went wrong while their time was being reserved. They can ask again.',
}

function ending(request: ShiftRequest) {
  switch (request.state) {
    case 'DECLINED': return request.declinedToInvite ? 'Declined to invite someone else. They can ask again if the shift opens again.' : undefined
    case 'EXPIRED': return 'Nobody answered in time. You can still invite this carer.'
    case 'CLOSED': return request.closeReason ? CLOSED[request.closeReason] : undefined
    default: return undefined
  }
}

/** A repeated answer can find the request in another state, so say what the service said. */
const booked = (result: ShiftRequestResult) =>
  result.state === 'ACCEPTED' ? 'The carer is booked.' : 'This request is not finished yet. Check what the page shows now.'

export function ShiftRequests({ booking, waiting, ended, onPage, action, onChange }: {
  booking: Booking
  waiting: Loaded<ShiftRequest[]>
  ended: Loaded<Page<ShiftRequest>>
  onPage: (page: number) => void
  action: Action
  onChange: () => void
}) {
  return (
    <section className="card">
      <h2>Carers who want this shift</h2>
      <Load from={waiting}>
        {(requests) =>
          requests.length === 0 ? (
            <p className="quiet">Nobody is waiting for an answer.</p>
          ) : (
            <>
              {requests.length > 1 && (
                <p className="quiet">
                  Who asked first is at the top. Accepting one books that carer, and the others are told that you chose someone else.
                </p>
              )}
              <ul className="rows">
                {requests.map((request) => (
                  <Waiting key={request.id} request={request} booking={booking} action={action} onChange={onChange} />
                ))}
              </ul>
            </>
          )
        }
      </Load>
      <Load from={ended}>
        {(result) => {
          const requests = result.content.filter((request) => !isOngoing(request))
          if (requests.length === 0 && result.totalPages <= 1) return null
          return (
            <details>
              <summary>Earlier requests</summary>
              <ul className="rows">
                {requests.map((request) => (
                  <li key={request.id}>
                    <div>
                      <strong><CarerName id={request.carerId} /></strong>
                      <p className="quiet">Asked <Moment at={request.askedAt} /></p>
                      {ending(request) && <p>{ending(request)}</p>}
                      {request.declineReason && <p>“{request.declineReason}”</p>}
                    </div>
                    <div className="badges"><RequestBadge request={request} /></div>
                  </li>
                ))}
              </ul>
              <Pager page={result} onPage={onPage} />
            </details>
          )
        }}
      </Load>
    </section>
  )
}

function Waiting({ request, booking, action, onChange }: {
  request: ShiftRequest
  booking: Booking
  action: Action
  onChange: () => void
}) {
  const api = useApi()
  // Only informs. If it can't be loaded, the request can still be answered: accepting checks everything again.
  const { data: carer } = useLoad(request.carerId, () => api.carer(request.carerId))
  const needed = booking.requiredQualifications ?? []
  return (
    <li>
      <div>
        <strong><CarerName id={request.carerId} /></strong>
        {carer && (
          <p>
            {[readable(carer.grade), ...carer.qualifications.filter((name) => needed.includes(name)).map(readable), carer.location].join(', ')}
          </p>
        )}
        <p className="quiet">Asked <Moment at={request.askedAt} /></p>
        {request.beingReserved ? (
          <p>
            {request.state === 'CHOSEN' ? 'This carer is being booked.' : "This carer's time is still being reserved, so you can't answer yet."}{' '}
            <button type="button" className="link" onClick={onChange}>Check again</button>
          </p>
        ) : (
          <p>
            {request.way === 'HOLD' ? 'Held for them until' : 'Answer by'} <Moment at={request.deadline} />.{' '}
            <TimeLeft until={request.deadline} onEnd={onChange} />
          </p>
        )}
      </div>
      {!request.beingReserved && (
        <div className="buttons">
          <button
            type="button" className="primary" disabled={action.busy}
            onClick={() => void action.run(`accept:${request.id}`, () => api.acceptRequest(request.id), booked)}
          >
            Accept and book<span className="visually-hidden"> <CarerName id={request.carerId} /></span>
          </button>
          <ReasonForm
            label="Decline" prompt="Why? (optional, the carer reads this)" confirm="Decline request" danger optional busy={action.busy}
            onSubmit={(reason) => action.run(
              `decline:${request.id}:${reason}`, () => api.declineRequest(request.id, reason || undefined),
              'Request declined. This carer can only ask again if the shift changes.',
            )}
          />
        </div>
      )}
    </li>
  )
}
