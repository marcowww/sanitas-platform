import { useState } from 'react'
import { useApi, usePersona } from '../auth/session'
import { InvitationBadge } from '../components/status'
import { Load, Moment, Pager, pounds, ShiftTime } from '../components/ui'
import { useLoad } from '../lib/useLoad'

export function Invitations() {
  const api = useApi()
  const { carerId = '' } = usePersona()
  const [{ all, page }, setView] = useState({ all: false, page: 0 })
  const invitations = useLoad(`${carerId}:${all}:${page}`, () =>
    api.carerInvitations(carerId, { status: all ? undefined : 'PENDING', page }),
  )

  return (
    <>
      <header className="page-head"><h1>Invitations</h1></header>
      <div className="tabs" role="group" aria-label="Show invitations">
        <button type="button" aria-pressed={!all} onClick={() => setView({ all: false, page: 0 })}>Waiting for you</button>
        <button type="button" aria-pressed={all} onClick={() => setView({ all: true, page: 0 })}>All</button>
      </div>
      <p className="notice">You can't accept or decline in the app yet. Please tell the care home your answer.</p>
      <Load from={invitations}>
        {(result) =>
          result.content.length === 0 ? (
            <p className="empty">{all ? 'You have no invitations.' : 'No invitations are waiting for you.'}</p>
          ) : (
            <>
              <ul className="cards">
                {result.content.map((invitation) => (
                  <li key={invitation.id} className="card">
                    <div className="card-head">
                      {invitation.shiftStartTime && invitation.shiftEndTime
                        ? <ShiftTime start={invitation.shiftStartTime} end={invitation.shiftEndTime} />
                        : <span>Shift time not available</span>}
                      <InvitationBadge invitation={invitation} />
                    </div>
                    <p>
                      {[invitation.shiftLocation, invitation.offeredHourlyRate !== null && pounds(invitation.offeredHourlyRate)]
                        .filter(Boolean).join(' · ')}
                    </p>
                    {invitation.message && <p className="message">“{invitation.message}”</p>}
                    {invitation.status === 'PENDING' && (
                      <p className="quiet">Answer by <Moment at={invitation.expiresAt} /></p>
                    )}
                  </li>
                ))}
              </ul>
              <Pager page={result} onPage={(next) => setView({ all, page: next })} />
              <p className="quiet">Details are as they were when you were invited. The shift may have been filled or cancelled since.</p>
            </>
          )
        }
      </Load>
    </>
  )
}
