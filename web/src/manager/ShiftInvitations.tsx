import type { Invitation, Page } from '../api/types'
import { InvitationBadge } from '../components/status'
import { Badge, CarerName, Load, Moment, Pager, softReason } from '../components/ui'
import type { Loaded } from '../lib/useLoad'

export function ShiftInvitations({ from, onPage, shiftClosed }: {
  from: Loaded<Page<Invitation>>
  onPage: (page: number) => void
  shiftClosed: boolean
}) {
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
                      <p className="quiet">Answer by <Moment at={invitation.expiresAt} /></p>
                      {invitation.responseReason && <p>“{invitation.responseReason}”</p>}
                    </div>
                    <div className="badges">
                      {invitation.softExclusionReasons.map((code) => (
                        <Badge key={code} tone="off">{softReason(code)}</Badge>
                      ))}
                      <InvitationBadge invitation={invitation} shiftClosed={shiftClosed} />
                    </div>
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
