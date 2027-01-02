import { type ReactNode, useEffect, useRef, useState } from 'react'
import type { ApiError } from '../api/http'
import type { Page } from '../api/types'
import { useApi } from '../auth/session'
import { formatClock, formatDay, formatRange, formatTimeLeft, formatUtc, isPast } from '../lib/time'
import type { Action } from '../lib/useAction'
import type { Loaded } from '../lib/useLoad'

type Reasons = Record<string, string>

const REASONS: Reasons = {
  SHIFT_NOT_OPEN: 'This shift is no longer open. Someone may have been booked, or it was cancelled.',
  SHIFT_ALREADY_STARTED: 'It is too late to invite someone: the shift has started or starts within 15 minutes.',
  CARER_NOT_ELIGIBLE: 'This carer does not meet the requirements for this shift.',
  CARER_UNAVAILABLE_OVERLAP: 'This carer is already booked for another shift at that time.',
  DUPLICATE_PENDING_INVITATION: 'This carer already has an unanswered invitation to this shift.',
  SHIFT_INVITATION_LIMIT_REACHED: 'This shift has reached its limit of unanswered invitations.',
  INVITATION_EXPIRED: 'This invitation has expired.',
  INVITATION_NOT_PENDING: 'This invitation has already been answered or closed.',
  TIMESHEET_ALREADY_SUBMITTED: 'Hours have already been submitted for this shift, so it can no longer be cancelled or given up.',
  SHIFT_NOT_AVAILABLE_NOW: 'This shift is not available right now. Refresh the list to see open shifts.',
  CARERS_WAITING: 'Carers are waiting for an answer on this shift. Answer their requests first, or decline them and invite.',
  REQUEST_LIMIT_REACHED: 'You have reached your limit of waiting shift requests. Wait for an answer or withdraw a request first.',
  APPLICANT_LIMIT_REACHED: 'This shift already has the maximum number of applicants. Refresh the list to see other open shifts.',
  REQUEST_TOO_LATE: 'It is too close to the start of this shift to request it.',
  REQUEST_DECLINED_BEFORE: 'You were declined for this shift already and cannot request it again unless the shift changes.',
  REQUESTS_OFF: 'This care home does not accept direct shift requests right now.',
  REQUEST_NOT_WAITING: 'This request is no longer waiting for an answer. Refresh to see its latest status.',
  REQUEST_EXPIRED: 'This shift request has expired.',
  SHIFT_TERMS_CHANGED: 'This shift changed while you were looking at it. Refresh to check the updated details before trying again.',
  TRY_AGAIN_SHORTLY: 'A previous change on this shift is still finishing. Wait a moment and try again.',
}

function explain(error: ApiError, reasons?: Reasons) {
  if (error.outcomeUnknown) {
    return {
      title: "We don't know if that worked",
      text: 'The change may or may not have been made. Check what the page shows now before you try again.',
    }
  }
  if (!error.answered) return { title: error.problem.title, text: 'Check that the services are running, then try again.' }
  const code = error.problem.reasonCode ?? ''
  const reason = reasons?.[code] ?? REASONS[code]
  if (reason) return { title: 'That was not possible', text: reason }
  if (error.status === 503) return { title: 'Temporarily unavailable', text: 'The service cannot answer right now. Try again shortly.' }
  if (error.status === 403) return { title: 'Not allowed', text: 'Your account does not have access to this.' }
  return { title: error.problem.title ?? 'Something went wrong', text: error.problem.detail }
}

export function Problem({ error, reasons, children }: { error: ApiError; reasons?: Reasons; children?: ReactNode }) {
  const { title, text } = explain(error, reasons)
  const { errors, correlationId } = error.problem
  return (
    <div className={`notice ${error.outcomeUnknown ? 'notice-unsure' : 'notice-bad'}`} role="alert">
      <strong>{title}</strong>
      {text && <p>{text}</p>}
      {errors && errors.length > 0 && (
        <ul>
          {errors.map((item) => (
            <li key={`${item.field}:${item.message}`}>{item.message}</li>
          ))}
        </ul>
      )}
      {correlationId && <p className="reference">Reference {correlationId}</p>}
      {children}
    </div>
  )
}

/** `reasons` replaces the usual wording of a refusal, for example when it is about the reader. */
export function ActionNotice({ action, reasons }: { action: Action; reasons?: Reasons }) {
  const { error, success } = action
  const place = useRef<HTMLDivElement>(null)
  useEffect(() => {
    // The button may be far down the page, out of sight of this message.
    if (error || success) place.current?.scrollIntoView?.({ block: 'center' })
  }, [error, success])
  return (
    <div ref={place}>
      {error && <Problem error={error} reasons={reasons} />}
      <div role="status">{success && <div className="notice notice-good">{success}</div>}</div>
    </div>
  )
}

/** Shows loading, failure or the loaded value. A reload keeps the previous value on screen. */
export function Load<T>({ from, children, missing }: {
  from: Loaded<T>
  children: (data: T) => ReactNode
  /** Shown for 404. */
  missing?: ReactNode
}) {
  if (from.data !== undefined) return <div aria-busy={from.loading}>{children(from.data)}</div>
  if (from.loading) return <p className="quiet" role="status">Loading…</p>
  if (!from.error) return null
  if (from.error.status === 404 && missing) return <>{missing}</>
  return (
    <Problem error={from.error}>
      <button type="button" onClick={from.reload}>Try again</button>
    </Problem>
  )
}

export function Pager({ page, onPage }: { page: Page<unknown>; onPage: (page: number) => void }) {
  if (page.totalPages <= 1) return null
  return (
    <nav className="pager" aria-label="Pages">
      <button type="button" disabled={page.first} onClick={() => onPage(page.page - 1)}>Previous</button>
      <span>Page {page.page + 1} of {page.totalPages}</span>
      <button type="button" disabled={page.last} onClick={() => onPage(page.page + 1)}>Next</button>
    </nav>
  )
}

export function Badge({ tone, children }: { tone: 'open' | 'booked' | 'done' | 'off' | 'attention'; children: ReactNode }) {
  return <span className={`badge badge-${tone}`}>{children}</span>
}

export function ShiftTime({ start, end }: { start: string; end: string }) {
  return (
    <span className="shift-time" title={`${formatUtc(start)} to ${formatUtc(end)}`}>
      <span className="shift-day">{formatDay(start)}</span>
      <span className="shift-hours">{formatRange(start, end)}</span>
    </span>
  )
}

export function Moment({ at }: { at: string }) {
  return <time dateTime={at} title={formatUtc(at)}>{formatDay(at)}, {formatClock(at)}</time>
}

/** The browser's clock can be a little ahead of the service, so once is not enough. */
const CHECKS_AFTER_END = 3

/** Counts down to the service's end time. At zero it asks the service instead of guessing. */
export function TimeLeft({ until, onEnd }: { until: string; onEnd: () => void }) {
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

export const pounds = (rate: number) =>
  `${new Intl.NumberFormat('en-GB', { style: 'currency', currency: 'GBP' }).format(rate)} an hour`

export const hours = (value: number) => `${value.toFixed(2)} hours`

export const miles = (distance: number | null) =>
  distance === null ? 'Distance not known' : `${distance.toFixed(1)} miles away`

const words: Record<string, string> = {
  EXCEEDS_CARER_TRAVEL_RADIUS: 'Further than they prefer to travel',
  DISTANCE_UNAVAILABLE: 'Distance not known',
}
export const softReason = (code: string) => words[code] ?? code

export const readable = (code: string) => {
  const text = code.replaceAll('_', ' ')
  return text === text.toUpperCase() && text.length > 4 ? text.charAt(0) + text.slice(1).toLowerCase() : text
}

export const shortId = (id: string) => id.slice(0, 8)

export function CarerName({ id }: { id: string }) {
  const api = useApi()
  const [found, setFound] = useState<{ id: string; name: string }>()
  useEffect(() => {
    let current = true
    api.carerName(id).then(
      (name) => current && setFound({ id, name }),
      () => {},
    )
    return () => {
      current = false
    }
  }, [api, id])
  return <>{found?.id === id ? found.name : `Carer ${shortId(id)}`}</>
}

/** A button that opens a short reason form. Used for changes that affect someone else. */
export function ReasonForm({ label, prompt, confirm, busy, danger, optional, onSubmit }: {
  label: string
  prompt: string
  confirm: string
  busy: boolean
  danger?: boolean
  optional?: boolean
  onSubmit: (reason: string) => Promise<boolean>
}) {
  const [open, setOpen] = useState(false)
  if (!open) {
    return <button type="button" className={danger ? 'danger' : undefined} onClick={() => setOpen(true)}>{label}</button>
  }
  return (
    <form
      className="inline-form"
      onSubmit={async (event) => {
        event.preventDefault()
        const reason = String(new FormData(event.currentTarget).get('reason')).trim()
        if ((reason || optional) && (await onSubmit(reason))) setOpen(false)
      }}
    >
      <label>
        {prompt}
        <input name="reason" required={!optional} maxLength={500} pattern={optional ? undefined : '.*\\S.*'} autoFocus />
      </label>
      <div className="buttons">
        <button type="submit" className={danger ? 'danger' : 'primary'} disabled={busy}>{confirm}</button>
        <button type="button" onClick={() => setOpen(false)}>Back</button>
      </div>
    </form>
  )
}
