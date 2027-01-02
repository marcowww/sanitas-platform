import { Link, useSearchParams } from 'react-router'
import type { BookingStatus } from '../api/types'
import { useApi } from '../auth/session'
import { ShiftStatus } from '../components/status'
import { CarerName, Load, Pager, pounds, readable, ShiftTime } from '../components/ui'
import { useLoad } from '../lib/useLoad'

const TABS: [string, BookingStatus | undefined][] = [
  ['All', undefined],
  ['Open', 'OPEN'],
  ['Held', 'HELD'],
  ['Booked', 'BOOKED'],
  ['Completed', 'COMPLETED'],
  ['Cancelled', 'CANCELLED'],
]

export function ShiftList() {
  const api = useApi()
  const [params, setParams] = useSearchParams()
  const status = TABS.find(([, value]) => value === params.get('status'))?.[1]
  const page = Math.max(0, Number.parseInt(params.get('page') ?? '0', 10) || 0)
  const shifts = useLoad(`${status}:${page}`, () => api.bookings({ status, page }))

  const show = (nextStatus: BookingStatus | undefined, nextPage: number) =>
    setParams({ ...(nextStatus && { status: nextStatus }), ...(nextPage > 0 && { page: String(nextPage) }) })

  return (
    <>
      <header className="page-head">
        <h1>Shifts</h1>
        <Link className="button primary" to="/shifts/new">Add a shift</Link>
      </header>
      <div className="tabs" role="group" aria-label="Show shifts">
        {TABS.map(([label, value]) => (
          <button key={label} type="button" aria-pressed={value === status} onClick={() => show(value, 0)}>{label}</button>
        ))}
      </div>
      <Load from={shifts}>
        {(result) =>
          result.content.length === 0 ? (
            <p className="empty">{status ? 'No shifts with this status.' : 'No shifts yet. Add the first one.'}</p>
          ) : (
            <>
              <div className="table-scroll">
                <table>
                  <thead>
                    <tr><th>When</th><th>Role</th><th>Where</th><th>Rate</th><th>Carer</th><th>Status</th></tr>
                  </thead>
                  <tbody>
                    {result.content.map((shift) => (
                      <tr key={shift.id}>
                        <td>
                          <Link className="row-link" to={`/shifts/${shift.id}`}>
                            <ShiftTime start={shift.startTime} end={shift.endTime} />
                          </Link>
                        </td>
                        <td>{readable(shift.grade)}</td>
                        <td>{shift.location}</td>
                        <td>{pounds(shift.hourlyRate)}</td>
                        <td>{shift.assignedCarerId ? <CarerName id={shift.assignedCarerId} /> : '–'}</td>
                        <td><ShiftStatus booking={shift} /></td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={result} onPage={(next) => show(status, next)} />
              <p className="quiet">Most recently added first.</p>
            </>
          )
        }
      </Load>
    </>
  )
}
