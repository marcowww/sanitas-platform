import { type FormEvent, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import type { Booking } from '../api/types'
import { useApi, usePersona } from '../auth/session'
import { ActionNotice, shortId } from '../components/ui'
import { fromInput, timeZoneName } from '../lib/time'
import { useAction } from '../lib/useAction'

export function NewShift() {
  const api = useApi()
  const { facilityIds } = usePersona()
  const navigate = useNavigate()
  const action = useAction()
  const [invalid, setInvalid] = useState<string>()

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const text = (name: string) => String(form.get(name) ?? '').trim()
    if (text('end') <= text('start')) return setInvalid('The shift must end after it starts.')
    if ((text('latitude') === '') !== (text('longitude') === '')) {
      return setInvalid('Enter both latitude and longitude, or neither.')
    }
    setInvalid(undefined)

    let created: Booking | undefined
    await action.run(
      'create',
      async () => {
        created = await api.createBooking({
          facilityId: text('facilityId'),
          shift: text('shift'),
          startTime: fromInput(text('start')),
          endTime: fromInput(text('end')),
          grade: text('grade'),
          hourlyRate: Number(text('hourlyRate')),
          location: text('location'),
          ...(text('latitude') && { latitude: Number(text('latitude')), longitude: Number(text('longitude')) }),
          specialRequirements: text('specialRequirements') || undefined,
          requiredQualifications: text('qualifications').split(',').map((item) => item.trim()).filter(Boolean),
        })
      },
      'Shift added.',
    )
    if (created) navigate(`/shifts/${created.id}`)
  }

  return (
    <>
      <header className="page-head"><h1>Add a shift</h1></header>
      <form className="card stack narrow" onSubmit={submit}>
        <label>
          Facility
          {facilityIds.length > 0 ? (
            <select name="facilityId" required>
              {facilityIds.map((id, index) => (
                <option key={id} value={id}>Facility {index + 1} ({shortId(id)})</option>
              ))}
            </select>
          ) : (
            <input name="facilityId" required placeholder="Facility ID" />
          )}
        </label>
        <div className="field-row">
          <label>Starts<input name="start" type="datetime-local" required /></label>
          <label>Ends<input name="end" type="datetime-local" required /></label>
          <label>
            Shift type
            <select name="shift"><option value="DAY">Day</option><option value="NIGHT">Night</option></select>
          </label>
        </div>
        <p className="quiet">Times are in {timeZoneName()}.</p>
        <div className="field-row">
          <label>
            Grade
            <input name="grade" required maxLength={64} list="grades" autoComplete="off" />
            <datalist id="grades">
              {['RN', 'RMN', 'HCA', 'SENIOR_CARER'].map((grade) => <option key={grade} value={grade} />)}
            </datalist>
          </label>
          <label>
            Hourly rate (£)
            <input name="hourlyRate" type="number" inputMode="decimal" required min={0.01} step={0.01} />
          </label>
        </div>
        <label>
          Required qualifications, separated by commas
          <input name="qualifications" placeholder="BLS, MEDICATION_ADMIN" autoComplete="off" />
        </label>
        <p className="quiet">Grade and qualifications must match the carer's record exactly.</p>
        <label>Location<input name="location" required maxLength={255} /></label>
        <details open>
          <summary>Map position</summary>
          <p className="quiet">
            Without it, only carers whose recorded location has exactly the same name are matched to this shift.
          </p>
          <div className="field-row">
            <label>Latitude<input name="latitude" type="number" step="any" min={-90} max={90} /></label>
            <label>Longitude<input name="longitude" type="number" step="any" min={-180} max={180} /></label>
          </div>
        </details>
        <label>Anything else to know (optional)<input name="specialRequirements" maxLength={255} /></label>
        {invalid && <p className="field-error" role="alert">{invalid}</p>}
        <ActionNotice action={action} />
        {action.error?.outcomeUnknown && (
          <p><Link to="/shifts">Check the shift list</Link> first, so the shift isn't added twice.</p>
        )}
        <div className="buttons">
          <button type="submit" className="primary" disabled={action.busy}>Add shift</button>
          <Link className="button" to="/shifts">Back</Link>
        </div>
      </form>
    </>
  )
}
