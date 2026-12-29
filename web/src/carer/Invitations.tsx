import { useState } from 'react'
import type { Invitation } from '../api/types'
import { useApi, usePersona } from '../auth/session'
import { InvitationBadge, isWaiting } from '../components/status'
import { ActionNotice, Load, Moment, Pager, pounds, ReasonForm, ShiftTime } from '../components/ui'
import { useAction } from '../lib/useAction'
import { useLoad } from '../lib/useLoad'

const REASONS = {
  SHIFT_NOT_OPEN: 'This shift is no longer open. Someone else may have been booked, or it was cancelled.',
  CARER_NOT_ELIGIBLE: 'You no longer meet the requirements for this shift.',
  CARER_UNAVAILABLE_OVERLAP: 'You are already booked for another shift at that time.',
  INVITATION_NOT_PENDING: 'This invitation is no longer open. The shift may have changed or been filled, or the care home withdrew it.',
}

export function Invitations() {
  const api = useApi()
  const { carerId = '' } = usePersona()
  const [{ all, page }, setView] = useState({ all: false, page: 0 })
  const invitations = useLoad(`${carerId}:${all}:${page}`, () =>
    api.carerInvitations(carerId, { status: all ? undefined : 'PENDING', page }),
  )
  const action = useAction(invitations.reload)
  const answer = async (invitation: Invitation, decision: 'ACCEPT' | 'DECLINE', reason = '') => {
    const done = await action.run(
      `${decision}:${invitation.id}:${reason}`,
      (key) => api.answerInvitation(invitation.id, decision, reason || undefined, key),
      decision === 'ACCEPT' ? "You're booked. The shift is now in My shifts." : 'You declined the invitation.',
    )
    // The answered invitation leaves this list, which may have been the only one on its page.
    if (done && !all) setView({ all, page: 0 })
    return done
  }

  return (
    <>
      <header className="page-head"><h1>Invitations</h1></header>
      <div className="tabs" role="group" aria-label="Show invitations">
        <button type="button" aria-pressed={!all} onClick={() => setView({ all: false, page: 0 })}>Waiting for you</button>
        <button type="button" aria-pressed={all} onClick={() => setView({ all: true, page: 0 })}>All</button>
      </div>
      <p className="quiet">Accepting books you for the shift straight away.</p>
      <ActionNotice action={action} reasons={REASONS} />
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
                    {invitation.responseReason && <p>Reason: “{invitation.responseReason}”</p>}
                    {invitation.status === 'PENDING' && (
                      <p className="quiet">Answer by <Moment at={invitation.expiresAt} /></p>
                    )}
                    {isWaiting(invitation) && (
                      <div className="card-actions">
                        <button type="button" className="primary" disabled={action.busy} onClick={() => void answer(invitation, 'ACCEPT')}>
                          Accept shift
                        </button>
                        <ReasonForm
                          label="Decline" prompt="Why? (optional, the care home sees this, no medical details)" confirm="Decline invitation"
                          optional busy={action.busy} onSubmit={(reason) => answer(invitation, 'DECLINE', reason)}
                        />
                      </div>
                    )}
                  </li>
                ))}
              </ul>
              <Pager page={result} onPage={(next) => setView({ all, page: next })} />
              <p className="quiet">Details are as they were when you were invited. If the shift has changed or been filled since, you may not be able to accept it.</p>
            </>
          )
        }
      </Load>
    </>
  )
}
