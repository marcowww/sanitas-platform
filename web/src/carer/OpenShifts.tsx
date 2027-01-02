import { useState } from 'react'
import { Link } from 'react-router'
import type { Carer } from '../api/types'
import { useApi, usePersona } from '../auth/session'
import { Badge, Load, miles, Pager, pounds, readable, ShiftTime } from '../components/ui'
import { formatDay } from '../lib/time'
import { useLoad } from '../lib/useLoad'

export function OpenShifts() {
  const api = useApi()
  const { carerId = '' } = usePersona()
  const [query, setQuery] = useState<{ maxDistance?: number; sortByDistance: boolean; page: number }>({
    sortByDistance: true,
    page: 0,
  })
  // Only explains the list. If it cannot be loaded, the list still works without the explanation.
  const { data: profile } = useLoad(carerId, () => api.carer(carerId))
  const shifts = useLoad(`${carerId}:${JSON.stringify(query)}`, () => api.eligibleShifts(carerId, query))

  return (
    <>
      <header className="page-head"><h1>Open shifts</h1></header>
      <p className="notice">
        These shifts fit your profile. Open one to see if you can take it yourself or if the care home invites carers.
      </p>
      {profile && <Limits profile={profile} />}
      <div className="field-row">
        <label>
          Distance
          <select
            value={query.maxDistance ?? ''}
            onChange={(e) => setQuery({ ...query, maxDistance: e.target.value ? Number(e.target.value) : undefined, page: 0 })}
          >
            <option value="">As in my profile</option>
            {[5, 10, 25].map((distance) => <option key={distance} value={distance}>Within {distance} miles</option>)}
          </select>
        </label>
        <label className="check">
          <input
            type="checkbox" checked={query.sortByDistance}
            onChange={(e) => setQuery({ ...query, sortByDistance: e.target.checked, page: 0 })}
          />
          Nearest first
        </label>
      </div>
      <Load from={shifts} missing={<p className="empty">Your list isn't ready yet. Try again in a few seconds.</p>}>
        {(result) =>
          result.content.length === 0 ? (
            <div className="empty">
              <p>No open shifts fit your profile{query.maxDistance ? ' at this distance' : ''} right now.</p>
              {profile?.status === 'ACTIVE' && <WhyEmpty profile={profile} />}
            </div>
          ) : (
            <>
              <ul className="cards">
                {result.content.map((shift) => (
                  <li key={shift.bookingId} className="card">
                    <div className="card-head">
                      <ShiftTime start={shift.startTime} end={shift.endTime} />
                      {shift.status === 'BOOKED' && <Badge tone="booked">You're booked</Badge>}
                    </div>
                    <p>{shift.location} · {miles(shift.distanceMiles)}</p>
                    <p>{readable(shift.grade)} · {pounds(shift.hourlyRate)}</p>
                    {shift.specialRequirements && <p className="quiet">{shift.specialRequirements}</p>}
                    {shift.status !== 'BOOKED' && (
                      <div className="card-actions">
                        <Link className="button" to={`/open-shifts/${shift.bookingId}`}>
                          See this shift<span className="visually-hidden">, {formatDay(shift.startTime)}</span>
                        </Link>
                      </div>
                    )}
                  </li>
                ))}
              </ul>
              <Pager page={result} onPage={(page) => setQuery({ ...query, page })} />
            </>
          )
        }
      </Load>
      <p className="quiet">
        This list can be slightly out of date. <button type="button" className="link" onClick={shifts.reload}>Refresh</button>
      </p>
    </>
  )
}

function Limits({ profile }: { profile: Carer }) {
  if (profile.status !== 'ACTIVE') {
    return (
      <p className="notice notice-unsure">
        Your account is {profile.status.toLowerCase()}, so no open shifts are shown. Please contact your organisation.
      </p>
    )
  }
  if (profile.maxTravelDistance === null) return null
  return (
    <p className="quiet">
      Shifts more than {profile.maxTravelDistance} miles away are hidden, because of your travel setting.{' '}
      <Link to="/profile">Change it</Link>
    </p>
  )
}

/** The usual reasons. The services decide, and don't say which one applies. */
function WhyEmpty({ profile }: { profile: Carer }) {
  return (
    <>
      <p>Open shifts are hidden when:</p>
      <ul>
        <li>they need another grade than yours ({readable(profile.grade)}), or a qualification you don't have on record</li>
        <li>they overlap a shift you are booked for</li>
        <li>they are too far away, or their distance is not known</li>
        <li>your right to work is not confirmed</li>
      </ul>
    </>
  )
}
