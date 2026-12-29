import { type FormEvent, type ReactNode, useState } from 'react'
import type { Booking, Page } from '../api/types'
import { useApi } from '../auth/session'
import { Load, miles, Pager, readable } from '../components/ui'
import { fromInput, timeZoneName } from '../lib/time'
import type { Action } from '../lib/useAction'
import { type Loaded, useLoad } from '../lib/useLoad'

interface Person {
  id: string
  name: string
  about: string
}

export function Candidates({ booking, action }: { booking: Booking; action: Action }) {
  const [everyone, setEveryone] = useState(false)
  return (
    <section className="card">
      <h2>Find a carer</h2>
      <div className="tabs" role="group" aria-label="Show carers">
        <button type="button" aria-pressed={!everyone} onClick={() => setEveryone(false)}>Matching this shift</button>
        <button type="button" aria-pressed={everyone} onClick={() => setEveryone(true)}>Everyone</button>
      </div>
      {everyone ? <Everyone booking={booking} action={action} /> : <Matching booking={booking} action={action} />}
    </section>
  )
}

function Matching({ booking, action }: { booking: Booking; action: Action }) {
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
        from={carers} booking={booking} action={action} onPage={setPage} canBook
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

function Everyone({ booking, action }: { booking: Booking; action: Action }) {
  const api = useApi()
  const [page, setPage] = useState(0)
  return (
    <>
      <p className="quiet">
        Invite someone who isn't on the matching list, for example because they prefer to travel less far. They
        still need the right grade, qualifications and free time.
      </p>
      <People
        from={useLoad(`${page}`, () => api.carers(page))} booking={booking} action={action} onPage={setPage}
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

function People<T>({ from, toPerson, booking, action, canBook, onPage, empty, missing }: {
  from: Loaded<Page<T>>
  toPerson: (item: T) => Person
  booking: Booking
  action: Action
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
                  {inviting === person.id ? (
                    <InviteForm
                      name={person.name} busy={action.busy} onBack={() => setInviting(undefined)}
                      onSubmit={async (details) => {
                        const body = { bookingId: booking.id, carerId: person.id, ...details }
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

function InviteForm({ name, busy, onSubmit, onBack }: {
  name: string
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
        <button type="submit" className="primary" disabled={busy}>Send invitation</button>
        <button type="button" onClick={onBack}>Back</button>
      </div>
    </form>
  )
}
