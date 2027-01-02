import { type FormEvent, type ReactNode, useState } from 'react'
import type { Booking, Page } from '../api/types'
import { useApi } from '../auth/session'
import { Badge, Load, miles, Pager, readable } from '../components/ui'
import { fromInput, timeZoneName } from '../lib/time'
import type { Action } from '../lib/useAction'
import { type Loaded, useLoad } from '../lib/useLoad'

interface Person {
  id: string
  name: string
  about: string
}

interface Props {
  booking: Booking
  /** The carers who wait for an answer. They have to be answered or declined before anyone else gets the shift. */
  waiting: string[]
  action: Action
}

export function Candidates({ booking, waiting, action }: Props) {
  const [everyone, setEveryone] = useState(false)
  return (
    <section className="card">
      <h2>{waiting.length > 0 ? 'Invite someone else' : 'Find a carer'}</h2>
      {waiting.length > 0 && (
        <p className="notice">
          {waiting.length === 1 ? 'A carer is' : `${waiting.length} carers are`} waiting for your answer above. If you invite someone else, they
          are declined in the same step. They can ask again if the shift opens again. You can book someone directly only after you
          have answered.
        </p>
      )}
      <div className="tabs" role="group" aria-label="Show carers">
        <button type="button" aria-pressed={!everyone} onClick={() => setEveryone(false)}>Matching this shift</button>
        <button type="button" aria-pressed={everyone} onClick={() => setEveryone(true)}>Everyone</button>
      </div>
      {everyone ? <Everyone booking={booking} waiting={waiting} action={action} /> : <Matching booking={booking} waiting={waiting} action={action} />}
    </section>
  )
}

function Matching({ booking, waiting, action }: Props) {
  const api = useApi()
  const [page, setPage] = useState(0)
  const carers = useLoad(`${booking.id}:${page}`, () => api.eligibleCarers(booking.id, page))
  return (
    <>
      <p className="quiet">
        This list can be slightly out of date. The rules are checked again when you book or invite someone.{' '}
        <button type="button" className="link" onClick={carers.reload}>Refresh</button>
      </p>
      <People
        from={carers} booking={booking} waiting={waiting} action={action} onPage={setPage} canBook={waiting.length === 0}
        toPerson={(carer) => ({
          id: carer.carerId,
          name: `${carer.firstName} ${carer.lastName}`,
          about: `${readable(carer.grade)}, ${carer.location}, ${miles(carer.distanceMiles)}`,
        })}
        empty="No carers match this shift at the moment."
        missing={<p className="empty">The list for this shift isn't ready yet. Refresh in a few seconds.</p>}
      />
    </>
  )
}

function Everyone({ booking, waiting, action }: Props) {
  const api = useApi()
  const [page, setPage] = useState(0)
  return (
    <>
      <p className="quiet">
        Invite someone who isn't on the matching list, for example because they prefer to travel less far. They
        still need the right grade, qualifications and free time.
      </p>
      <People
        from={useLoad(`${page}`, () => api.carers(page))} booking={booking} waiting={waiting} action={action} onPage={setPage}
        toPerson={(carer) => ({
          id: carer.id,
          name: `${carer.firstName} ${carer.lastName}`,
          about: `${readable(carer.grade)}, ${carer.location}${carer.status === 'ACTIVE' ? '' : `, ${readable(carer.status)}`}`,
        })}
        empty="Your organisation has no carers yet."
      />
    </>
  )
}

function People<T>({ from, toPerson, booking, waiting, action, canBook, onPage, empty, missing }: Props & {
  from: Loaded<Page<T>>
  toPerson: (item: T) => Person
  canBook?: boolean
  onPage: (page: number) => void
  empty: string
  missing?: ReactNode
}) {
  const api = useApi()
  const [inviting, setInviting] = useState<string>()
  return (
    <Load from={from} missing={missing}>
      {(result) =>
        result.content.length === 0 ? (
          <p className="empty">{empty}</p>
        ) : (
          <>
            <ul className="rows">
              {result.content.map(toPerson).map((person) => (
                <li key={person.id}>
                  <div>
                    <strong>{person.name}</strong>
                    <p className="quiet">{person.about}</p>
                  </div>
                  {waiting.includes(person.id) ? (
                    <Badge tone="attention">Waiting for your answer</Badge>
                  ) : inviting === person.id ? (
                    <InviteForm
                      name={person.name} declining={waiting.length > 0} busy={action.busy} onBack={() => setInviting(undefined)}
                      onSubmit={async (details) => {
                        const body = { bookingId: booking.id, carerId: person.id, ...details, ...(waiting.length > 0 && { declineWaiting: true }) }
                        const sent = await action.run(`invite:${JSON.stringify(body)}`, (key) => api.invite(body, key), `Invitation sent to ${person.name}.`)
                        if (sent) setInviting(undefined)
                      }}
                    />
                  ) : (
                    <div className="buttons">
                      <button type="button" onClick={() => setInviting(person.id)} aria-label={`Invite ${person.name}`}>Invite</button>
                      {canBook && (
                        <button
                          type="button" className="primary" disabled={action.busy} aria-label={`Book ${person.name}`}
                          onClick={() => void action.run(`assign:${person.id}`, (key) => api.assignCarer(booking.id, person.id, key), `${person.name} is booked.`)}
                        >
                          Book
                        </button>
                      )}
                    </div>
                  )}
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

function InviteForm({ name, declining, busy, onSubmit, onBack }: {
  name: string
  declining: boolean
  busy: boolean
  onSubmit: (details: { message?: string; expiresAt?: string }) => Promise<void>
  onBack: () => void
}) {
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const expires = String(form.get('expires'))
    void onSubmit({
      message: String(form.get('message')).trim() || undefined,
      expiresAt: expires ? fromInput(expires) : undefined,
    })
  }
  return (
    <form className="inline-form" onSubmit={submit} aria-label={`Invite ${name}`}>
      <label>Message (optional)<input name="message" maxLength={1000} autoFocus /></label>
      <label>
        Answer by ({timeZoneName()})
        <input name="expires" type="datetime-local" />
      </label>
      <p className="quiet">Leave empty for 24 hours, or until the shift starts if that is sooner.</p>
      <div className="buttons">
        <button type="submit" className="primary" disabled={busy}>{declining ? 'Decline who is waiting and invite' : 'Send invitation'}</button>
        <button type="button" onClick={onBack}>Back</button>
      </div>
    </form>
  )
}
