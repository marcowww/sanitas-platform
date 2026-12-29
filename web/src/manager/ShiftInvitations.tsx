import { useState } from 'react'
import type { Invitation, Page } from '../api/types'
import { useApi } from '../auth/session'
import { InvitationBadge } from '../components/status'
import { Badge, CarerName, Load, Moment, Pager, softReason } from '../components/ui'
import { type Loaded, useLoad } from '../lib/useLoad'

export function ShiftInvitations({ id, first, shiftClosed }: {
  id: string
  first: Loaded<Page<Invitation>>
  shiftClosed: boolean
}) {
  const [page, setPage] = useState(0)
  return (
    <section className="card">
      <h2>Invitations</h2>
      {page === 0 ? <List from={first} onPage={setPage} shiftClosed={shiftClosed} />
        : <LaterPage id={id} page={page} onPage={setPage} shiftClosed={shiftClosed} />}
    </section>
  )
}

interface ListProps {
  onPage: (page: number) => void
  shiftClosed: boolean
}

function LaterPage({ id, page, ...rest }: ListProps & { id: string; page: number }) {
  const api = useApi()
  return <List from={useLoad(`${id}:${page}`, () => api.shiftInvitations(id, page))} {...rest} />
}

function List({ from, onPage, shiftClosed }: ListProps & { from: Loaded<Page<Invitation>> }) {
  return (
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
  )
}
