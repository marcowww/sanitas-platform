import { useEffect, useRef, useState } from 'react'
import type { ShiftRequest, ShiftRequestCloseReason, ShiftRequestResult } from '../api/types'
import { useApi } from '../auth/session'
import { Badge, Moment } from '../components/ui'
import { formatClock, formatDay, formatTimeLeft, isPast } from '../lib/time'
import type { Action } from '../lib/useAction'

/** Why a carer can't take a shift or withdraw a request, said to that carer. */
export const REQUEST_REASONS: Record<string, string> = {
  SHIFT_NOT_OPEN: 'This shift is no longer open. Someone else was quicker, or the care home cancelled it.',
  SHIFT_NOT_AVAILABLE_NOW: "This shift isn't open right now. It comes back to your list if it opens again.",
  REQUESTS_OFF: "Invitation only. This care home invites carers to its shifts, so you can't take this one yourself.",
  CARER_UNAVAILABLE_OVERLAP: 'You already have a shift at that time, booked or held for you.',
  CARER_NOT_ELIGIBLE: "You can't take this shift, because you don't meet all of its requirements. Your organisation can check your details.",
  REQUEST_LIMIT_REACHED: "You're already waiting for an answer on another shift. Withdraw that request to take this one.",
  APPLICANT_LIMIT_REACHED: "Enough carers have applied for this shift already, so it doesn't take more applications.",
  REQUEST_TOO_LATE: 'This shift starts too soon to ask for.',
  REQUEST_DECLINED_BEFORE: 'The care home already declined your request for this shift. You can ask again only if the shift changes.',
  SHIFT_TERMS_CHANGED: 'This shift has just changed, so nothing was sent. Check the details below before you try again.',
  TRY_AGAIN_SHORTLY: 'An earlier change to this shift is still finishing. Wait a minute and try again.',
  REQUEST_NOT_WAITING: 'This request was already answered or closed. The page shows what happened.',
  REQUEST_EXPIRED: 'This request had already run out of time.',
}

const CLOSED: Record<ShiftRequestCloseReason, string> = {
  OTHER_CARER_CHOSEN: 'The care home chose someone else.',
  TERMS_CHANGED: 'The shift changed, so your request was closed. You can ask again if the new details suit you.',
  SHIFT_CANCELLED: 'The care home cancelled this shift.',
  NOT_ELIGIBLE: "You didn't meet all the requirements for this shift.",
  NOT_AVAILABLE: 'You already had a shift at that time.',
  INTERRUPTED: "Something went wrong while your time was being reserved, so the shift wasn't held for you. You can ask again.",
}

export const isOngoing = (request: ShiftRequestResult) => request.state === 'WAITING' || request.state === 'CHOSEN'

function ending(request: ShiftRequestResult & Partial<ShiftRequest>) {
  switch (request.state) {
    case 'ACCEPTED': return 'The care home accepted your request.'
    case 'DECLINED': return 'The care home declined your request.'
    case 'WITHDRAWN': return 'You withdrew your request.'
    case 'EXPIRED': return "The care home didn't answer in time."
    case 'CLOSED': return (request.closeReason && CLOSED[request.closeReason]) || 'Your request was closed.'
    default: return ''
  }
}

/** Says what really came out, because a repeated request can have been answered in the meantime. */
export function describe(result: ShiftRequestResult) {
  if (result.state === 'ACCEPTED') return "The care home accepted. You're booked, and the shift is in My shifts."
  if (!isOngoing(result)) return ending(result)
  if (result.state === 'WAITING' && result.beingReserved) return "We're still reserving your time. The shift isn't held for you yet."
  const done = result.way === 'HOLD' ? 'The shift is held for you.' : 'You applied for this shift.'
  return `${done} You're not booked yet: the care home has until ${formatDay(result.deadline)}, ${formatClock(result.deadline)} to answer.`
}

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

/** What happens now, or how it ended. `onChange` asks the service again. */
export function RequestProgress({ request, onChange }: { request: ShiftRequest; onChange: () => void }) {
  if (!isOngoing(request)) {
    return (
      <>
        <p>{ending(request)}</p>
        {request.declineReason && <p>Reason: “{request.declineReason}”</p>}
      </>
    )
  }
  if (request.state === 'WAITING' && request.beingReserved) {
    return (
      <p>
        We're still reserving your time, so the shift isn't held for you yet. This normally takes a few seconds.
        If something went wrong, your request is closed within a few minutes and you can ask again.{' '}
        <button type="button" className="link" onClick={onChange}>Check again</button>
      </p>
    )
  }
  return (
    <>
      <p>{request.way === 'HOLD' ? 'The shift is held for you.' : 'You applied. Other carers can apply too.'} You're not booked yet.</p>
      <p>The care home has until <Moment at={request.deadline} /> to answer. <TimeLeft until={request.deadline} onEnd={onChange} /></p>
    </>
  )
}

/** The browser's clock can be a little ahead of the service, so once is not enough. */
const CHECKS_AFTER_END = 3

/** Counts down to the service's end time. At zero it asks the service instead of guessing. */
function TimeLeft({ until, onEnd }: { until: string; onEnd: () => void }) {
  const [, tick] = useState(0)
  const checks = useRef(0)
  const ended = useRef(onEnd)
  ended.current = onEnd
  useEffect(() => {
    checks.current = 0
    const timer = setInterval(() => {
      if (isPast(until)) {
        checks.current++
        ended.current()
        if (checks.current === CHECKS_AFTER_END) clearInterval(timer)
      }
      tick((n) => n + 1)
    }, 10_000)
    return () => clearInterval(timer)
  }, [until])
  if (!isPast(until)) return <strong>{formatTimeLeft(until)} left.</strong>
  if (checks.current < CHECKS_AFTER_END) return <strong>The time is up. Checking what happened…</strong>
  return <><strong>The time is up.</strong> <button type="button" className="link" onClick={onEnd}>Check again</button></>
}

export function WithdrawButton({ request, action }: { request: ShiftRequest; action: Action }) {
  const api = useApi()
  const [asking, setAsking] = useState(false)
  if (!asking) return <button type="button" onClick={() => setAsking(true)}>Withdraw my request</button>
  return (
    <div className="stack-tight">
      <p>{request.way === 'HOLD' ? 'The shift then opens for other carers again.' : 'The care home then no longer sees you as waiting.'}</p>
      <div className="buttons">
        <button
          type="button" className="danger" disabled={action.busy}
          onClick={() => void action.run(`withdraw:${request.id}`, () => api.withdrawRequest(request.id), describe)}
        >
          Yes, withdraw
        </button>
        <button type="button" onClick={() => setAsking(false)}>Back</button>
      </div>
    </div>
  )
}
