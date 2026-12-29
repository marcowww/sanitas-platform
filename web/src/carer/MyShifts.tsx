import { useState } from 'react'
import type { Booking } from '../api/types'
import { useApi, usePersona } from '../auth/session'
import { HoursForm } from '../components/HoursForm'
import { HoursSummary } from '../components/HoursSummary'
import { ActionNotice, Badge, Load, Pager, pounds, readable, ReasonForm, ShiftTime } from '../components/ui'
import { isPast } from '../lib/time'
import { type Action, useAction } from '../lib/useAction'
import { useLoad } from '../lib/useLoad'

export function MyShifts() {
  const api = useApi()
  const [{ status, page }, setView] = useState<{ status: 'BOOKED' | 'COMPLETED'; page: number }>({ status: 'BOOKED', page: 0 })
  const shifts = useLoad(`${status}:${page}`, () => api.bookings({ status, assignedToMe: true, page }))
  const action = useAction(shifts.reload)

  return (
    <>
      <header className="page-head"><h1>My shifts</h1></header>
      <div className="tabs" role="group" aria-label="Show shifts">
        <button type="button" aria-pressed={status === 'BOOKED'} onClick={() => setView({ status: 'BOOKED', page: 0 })}>Booked</button>
        <button type="button" aria-pressed={status === 'COMPLETED'} onClick={() => setView({ status: 'COMPLETED', page: 0 })}>Completed</button>
      </div>
      <ActionNotice action={action} />
      <Load from={shifts}>
        {(result) =>
          result.content.length === 0 ? (
            <p className="empty">{status === 'BOOKED' ? 'You have no booked shifts.' : 'You have no completed shifts yet.'}</p>
          ) : (
            <>
              <ul className="cards">
                {result.content.map((shift) => <MyShift key={shift.id} shift={shift} action={action} />)}
              </ul>
              <Pager page={result} onPage={(next) => setView({ status, page: next })} />
            </>
          )
        }
      </Load>
    </>
  )
}

function MyShift({ shift, action }: { shift: Booking; action: Action }) {
  const api = useApi()
  const { carerId = '' } = usePersona()
  const started = isPast(shift.startTime)
  const submitted = shift.timesheetStatus === 'SUBMITTED'

  return (
    <li className="card">
      <div className="card-head">
        <ShiftTime start={shift.startTime} end={shift.endTime} />
        {shift.status === 'COMPLETED' ? <Badge tone="done">Hours approved</Badge>
          : submitted ? <Badge tone="attention">Waiting for approval</Badge>
          : <Badge tone="booked">Booked</Badge>}
      </div>
      <p>{shift.location}</p>
      <p>{readable(shift.grade)} · {pounds(shift.hourlyRate)}</p>
      {shift.specialRequirements && <p className="quiet">{shift.specialRequirements}</p>}
      {shift.timesheetStatus !== 'NONE' && <HoursSummary booking={shift} />}
      {shift.status === 'BOOKED' && started && (
        <details>
          <summary>{submitted ? 'Correct my hours' : 'Submit my hours'}</summary>
          <HoursForm
            key={shift.timesheetSubmittedAt} booking={shift} mode="submit" busy={action.busy}
            onSubmit={(hours) =>
              void action.run(`hours:${shift.id}:${JSON.stringify(hours)}`, () => api.submitHours(shift.id, hours), 'Hours submitted. The manager will check them.')
            }
          />
        </details>
      )}
      {shift.status === 'BOOKED' && !started && (
        <div className="card-actions">
          <ReasonForm
            label="I can't work this shift" prompt="Why can't you work it? (no medical details)" confirm="Give up this shift" danger busy={action.busy}
            onSubmit={(reason) =>
              action.run(`giveup:${shift.id}:${reason}`, (key) => api.removeCarer(shift.id, carerId, reason, key), 'You are no longer booked for that shift.')
            }
          />
        </div>
      )}
    </li>
  )
}
