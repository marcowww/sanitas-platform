import { useApi, usePersona } from '../auth/session'
import { ActionNotice, Load, readable } from '../components/ui'
import { useAction } from '../lib/useAction'
import { useLoad } from '../lib/useLoad'

/** The platform's default limit. The service enforces the real one. */
const MAX_MILES = 50

export function Profile() {
  const api = useApi()
  const { carerId = '' } = usePersona()
  const profile = useLoad(carerId, () => api.carer(carerId))
  const action = useAction(profile.reload)

  return (
    <>
      <header className="page-head"><h1>Profile</h1></header>
      <ActionNotice action={action} />
      <Load from={profile} missing={<p className="empty">Your profile could not be found.</p>}>
        {(carer) => (
          <>
            <section className="card">
              <h2>{carer.firstName} {carer.lastName}</h2>
              <dl className="facts">
                <div><dt>Grade</dt><dd>{readable(carer.grade)}</dd></div>
                <div><dt>Qualifications</dt><dd>{carer.qualifications.map(readable).join(', ') || 'None recorded'}</dd></div>
                <div><dt>Based in</dt><dd>{carer.location}</dd></div>
              </dl>
              <p className="quiet">Your organisation keeps these details up to date.</p>
            </section>
            <form
              className="card stack"
              onSubmit={(event) => {
                event.preventDefault()
                const distance = Number(new FormData(event.currentTarget).get('distance'))
                void action.run(`distance:${distance}`, () => api.setTravelDistance(carerId, distance), 'Saved. Your open shifts will update shortly.')
              }}
            >
              <label>
                How far will you travel? (miles, up to {MAX_MILES})
                <input
                  key={carer.maxTravelDistance} name="distance" type="number" inputMode="numeric" required
                  min={0} max={MAX_MILES} step={1} defaultValue={carer.maxTravelDistance ?? ''}
                />
              </label>
              <p className="quiet">Care homes can still invite you to shifts further away.</p>
              <div className="buttons"><button type="submit" className="primary" disabled={action.busy}>Save</button></div>
            </form>
          </>
        )}
      </Load>
    </>
  )
}
