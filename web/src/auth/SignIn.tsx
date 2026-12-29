import { type ChangeEvent, type FormEvent, useMemo, useState } from 'react'
import { createApi } from '../api/endpoints'
import { createRequest } from '../api/http'
import { Load, Pager, readable, shortId } from '../components/ui'
import { useLoad } from '../lib/useLoad'
import { devTokenSource, type Persona, useSession } from './session'
import { parseManifest, recallTestData, rememberTestData, type TestOrganisation } from './testData'

export function SignIn() {
  return (
    <main className="sign-in">
      <h1>Sanitas</h1>
      {import.meta.env.DEV ? <DevSignIn /> : <p className="empty">Sign-in has not been set up for this build.</p>}
    </main>
  )
}

function DevSignIn() {
  const [organisations, setOrganisations] = useState(recallTestData)
  const [chosen, setChosen] = useState(0)
  const [invalid, setInvalid] = useState<string>()

  const use = (text: string) => {
    try {
      const found = parseManifest(text)
      rememberTestData(found)
      setOrganisations(found)
      setChosen(0)
      setInvalid(undefined)
    } catch (error) {
      setInvalid((error as Error).message)
    }
  }

  const openFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0]
    if (file) use(await file.text())
  }

  const enter = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const facilityIds = String(form.get('facilities')).split(/[\s,]+/).filter(Boolean)
    use(JSON.stringify({ organisations: [{ organisationId: String(form.get('organisation')).trim(), facilityIds }] }))
  }

  const organisation = organisations[chosen]
  return (
    <>
      <p className="notice">Local testing only. Anyone can be anyone here, so use synthetic data.</p>
      <section className="card stack">
        <h2>Test data</h2>
        <label>
          File written by <code>generate-synthetic-data.py --output</code>
          <input type="file" accept="application/json,.json" onChange={openFile} />
        </label>
        <details>
          <summary>Type the IDs instead</summary>
          <form className="stack" onSubmit={enter}>
            <label>Organisation ID<input name="organisation" required /></label>
            <label>Facility IDs, separated by commas<input name="facilities" /></label>
            <div className="buttons"><button type="submit">Use these</button></div>
          </form>
        </details>
        {invalid && <p className="field-error" role="alert">{invalid}</p>}
      </section>
      {organisation && (
        <section className="card stack">
          <h2>Sign in as</h2>
          {organisations.length > 1 && (
            <label>
              Organisation
              <select value={chosen} onChange={(e) => setChosen(Number(e.target.value))}>
                {organisations.map((entry, index) => (
                  <option key={entry.organisationId} value={index}>Organisation {index + 1} ({shortId(entry.organisationId)})</option>
                ))}
              </select>
            </label>
          )}
          <People key={organisation.organisationId} organisation={organisation} />
        </section>
      )}
    </>
  )
}

function People({ organisation }: { organisation: TestOrganisation }) {
  const { signIn } = useSession()
  const { organisationId, facilityIds } = organisation
  const admin = useMemo<Persona>(
    () => ({ role: 'ORG_ADMIN', name: 'Organisation admin', subject: `web-admin-${shortId(organisationId)}`, organisationId, facilityIds }),
    [organisationId, facilityIds],
  )
  const api = useMemo(() => createApi(createRequest(devTokenSource(admin))), [admin])
  const [page, setPage] = useState(0)
  const carers = useLoad(`${organisationId}:${page}`, () => api.carers(page))

  return (
    <>
      <div className="buttons">
        <button type="button" onClick={() => signIn(admin)}>Organisation admin</button>
        {facilityIds.map((id, index) => (
          <button
            key={id} type="button"
            onClick={() => signIn({
              role: 'FACILITY_MANAGER', name: `Manager, facility ${index + 1}`, subject: `web-manager-${shortId(id)}`,
              organisationId, facilityIds: [id],
            })}
          >
            Manager, facility {index + 1}
          </button>
        ))}
      </div>
      <h3>Carers</h3>
      <Load from={carers}>
        {(result) => result.content.length === 0 ? <p className="quiet">This organisation has no carers.</p> : (
          <>
            <ul className="people">
              {result.content.map((carer) => (
                <li key={carer.id}>
                  <button
                    type="button"
                    onClick={() => signIn({
                      role: 'CARER', name: `${carer.firstName} ${carer.lastName}`, subject: `web-carer-${carer.id}`,
                      organisationId, facilityIds: [], carerId: carer.id,
                    })}
                  >
                    <strong>{carer.firstName} {carer.lastName}</strong>
                    <span className="quiet">{readable(carer.grade)}, {carer.location}</span>
                  </button>
                </li>
              ))}
            </ul>
            <Pager page={result} onPage={setPage} />
          </>
        )}
      </Load>
    </>
  )
}
