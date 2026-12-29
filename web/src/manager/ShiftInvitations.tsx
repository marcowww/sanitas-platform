import type { Invitation, Page } from '../api/types'
import { useApi } from '../auth/session'
import { InvitationBadge, isWaiting } from '../components/status'
import { Badge, CarerName, Load, Moment, Pager, ReasonForm, softReason } from '../components/ui'
import type { Action } from '../lib/useAction'
import type { Loaded } from '../lib/useLoad'

export function ShiftInvitations({ from, onPage, shiftClosed, action }: {
  from: Loaded<Page<Invitation>>
  onPage: (page: number) => void
  shiftClosed: boolean
  action: Action
}) {
  const api = useApi()
  return (
    <section className="card">
      <h2>Invitations</h2>
      <Load from={from}>
        {(result) =>
          result.totalElements === 0 ? (
            <p className="quiet">Nobody has been invited to this shift.</p>
          ) : (
            <>
              <ul className="rows">
                {result.content.map((invitation) => (
                  <li key={invitation.id}>
                    <div>
                      <strong><CarerName id={invitation.carerId} /></strong>
                      {invitation.status === 'PENDING' && <p className="quiet">Answer by <Moment at={invitation.expiresAt} /></p>}
                      {invitation.responseReason && <p>“{invitation.responseReason}”</p>}
                    </div>
                    <div className="badges">
                      {invitation.softExclusionReasons.map((code) => (
                        <Badge key={code} tone="off">{softReason(code)}</Badge>
                      ))}
                      <InvitationBadge invitation={invitation} shiftClosed={shiftClosed} />
                    </div>
                    {isWaiting(invitation) && !shiftClosed && (
                      <ReasonForm
                        label="Withdraw" prompt="Why? (optional, the carer can see this)" confirm="Withdraw invitation" danger optional busy={action.busy}
                        onSubmit={(reason) =>
                          action.run(
                            `withdraw:${invitation.id}:${reason}`,
                            (key) => api.withdrawInvitation(invitation.id, reason || undefined, key), 'Invitation withdrawn.',
                          )
                        }
                      />
                    )}
                  </li>
                ))}
              </ul>
              <Pager page={result} onPage={onPage} />
            </>
          )
        }
      </Load>
    </section>
  )
}
