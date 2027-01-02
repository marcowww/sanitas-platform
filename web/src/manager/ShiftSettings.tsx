import { type FormEvent, type ReactNode, useId, useState } from 'react'
import { ApiError } from '../api/http'
import type { ShiftRules, ShiftSettings as Settings, WayOfTakingShifts } from '../api/types'
import { useApi, usePersona } from '../auth/session'
import { ActionNotice, Load, Moment, shortId } from '../components/ui'
import { formatDuration } from '../lib/time'
import { useAction } from '../lib/useAction'
import { asApiError, useLoad } from '../lib/useLoad'

const WAYS: Record<WayOfTakingShifts, [name: string, meaning: string]> = {
  HOLD: ['One carer at a time', 'The first carer to ask holds the shift until you answer. Nobody else can take it meanwhile.'],
  APPLY: ['Several carers can apply', 'You choose one of them. Applying does not reserve a carer’s time.'],
  OFF: ['Invitation only', 'Carers can’t ask for shifts. You invite or book them.'],
}

type NumberName = Exclude<keyof ShiftRules, 'way'>

const people = (count: number) => String(count)

/** The service enforces the limits. They are repeated here only to tell people what is allowed. */
const NUMBERS: Record<NumberName, { label: string; min: number; max: number; show: (value: number) => string }> = {
  holdMinutes: { label: 'How long a carer holds a shift', min: 15, max: 2880, show: formatDuration },
  shortNoticeHoldMinutes: { label: 'How long, when the shift starts within 24 hours', min: 15, max: 720, show: formatDuration },
  applicationMinutes: { label: 'How long an application waits for an answer', min: 60, max: 20160, show: formatDuration },
  maxApplicantsPerShift: { label: 'Most carers who can apply for one shift', min: 1, max: 50, show: people },
  latestMinutesBeforeStart: { label: 'Latest moment to ask, before the shift starts', min: 15, max: 2880, show: formatDuration },
  maxWaitingPerCarer: { label: 'Requests a carer can have waiting at once', min: 1, max: 5, show: people },
}
const allowed = ({ min, max, show }: (typeof NUMBERS)[NumberName]) => `${show(min)} to ${show(max)}`

const ORGANISATION = 'organisation'

export function ShiftSettings() {
  const { role, facilityIds } = usePersona()
  const isAdmin = role === 'ORG_ADMIN'
  const [scope, setScope] = useState(isAdmin ? ORGANISATION : facilityIds[0])

  return (
    <>
      <header className="page-head"><h1>How carers take shifts</h1></header>
      <p className="notice">
        Carers can’t ask for shifts yet. What you choose here applies once that is switched on.
      </p>
      {(isAdmin || facilityIds.length > 1) && (
        <label className="narrow">
          Settings for
          <select value={scope} onChange={(event) => setScope(event.target.value)}>
            {isAdmin && <option value={ORGANISATION}>The whole organisation</option>}
            {facilityIds.map((id, index) => <option key={id} value={id}>Facility {index + 1} ({shortId(id)})</option>)}
          </select>
        </label>
      )}
      {scope
        ? <SettingsOf key={scope} facilityId={scope === ORGANISATION ? undefined : scope} />
        : <p className="empty">Your account isn’t linked to a care home.</p>}
    </>
  )
}

function SettingsOf({ facilityId }: { facilityId?: string }) {
  const api = useApi()
  const settings = useLoad(facilityId ?? ORGANISATION, () => api.shiftSettings(facilityId))
  const action = useAction(settings.reload)
  const [discarded, setDiscarded] = useState(0)

  const save = (version: number | null, rules: Partial<ShiftRules>) =>
    action.run(
      'save',
      async () => {
        try {
          await api.saveShiftSettings(facilityId, { ...rules, version: version ?? undefined })
        } catch (caught) {
          // What was typed may or may not be saved, so it must not stay on screen as if it were.
          if (asApiError(caught).outcomeUnknown) setDiscarded((count) => count + 1)
          throw caught
        }
      },
      'Saved. This applies to new requests. Carers who are already waiting keep the rules they asked under.',
    )

  return (
    <>
      <ActionNotice action={{ ...action, error: action.error && inPlainWords(action.error) }} />
      <Load from={settings}>
        {(loaded) => (
          // A new version fills the form again. After a refusal the version is the same, and so is what was typed.
          <SettingsForm
            key={`${loaded.version}:${discarded}`} settings={loaded} busy={action.busy || settings.loading}
            onSave={(rules) => save(loaded.version, rules)}
          />
        )}
      </Load>
    </>
  )
}

function inPlainWords(error: ApiError) {
  if (error.status === 409 && !error.problem.reasonCode) {
    return new ApiError(409, {
      ...error.problem,
      title: 'Your changes were not saved',
      detail: 'Someone else changed these settings while you had them open. The page now shows theirs. Make your changes again if you still want them.',
    }, false, true)
  }
  const errors = error.problem.errors?.map(({ field, message }) => {
    const setting = NUMBERS[field as NumberName]
    return { field, message: setting ? `${setting.label}: choose from ${allowed(setting)}.` : message }
  })
  if (!errors?.length && error.status !== 400) return error
  // A number too large for the service to read comes back without a list, but with the field's internal name
  const unread = Object.entries(NUMBERS).find(([name]) => error.problem.detail?.startsWith(`${name} `))?.[1]
  const detail = errors?.length ? undefined
    : unread ? `${unread.label}: choose from ${allowed(unread)}.`
    : 'Check that every value is within the limits shown below its field.'
  return new ApiError(error.status, { ...error.problem, title: 'Your changes were not saved', detail, errors },
    error.outcomeUnknown, error.answered)
}

/** Two decimals of an hour are exact enough to find the minute again. */
const inUnit = (minutes: number, unit: number) => String(Math.round((minutes / unit) * 100) / 100)

function SettingsForm({ settings, busy, onSave }: {
  settings: Settings
  busy: boolean
  onSave: (rules: Partial<ShiftRules>) => void
}) {
  const { own, inherited, facilityId } = settings
  const fallback = facilityId ? 'the organisation’s setting' : 'the standard setting'

  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const rules: Partial<ShiftRules> = { way: (form.get('way') || undefined) as WayOfTakingShifts | undefined }
    for (const name of Object.keys(NUMBERS) as NumberName[]) {
      const value = form.get(name)
      if (value) rules[name] = Math.round(Number(value) * Number(form.get(`${name}.unit`) ?? 1))
    }
    onSave(rules)
  }

  const number = (name: NumberName) =>
    <NumberField key={name} name={name} own={own[name]} inherited={inherited[name]} fallback={fallback} />

  return (
    <form className="card stack narrow" onSubmit={submit}>
      <fieldset className="stack">
        <legend>How can carers ask for a shift?</legend>
        <Choice value="" checked={own.way === null} name={`Use ${fallback}`}>Now: {WAYS[inherited.way][0].toLowerCase()}.</Choice>
        {(Object.keys(WAYS) as WayOfTakingShifts[]).map((way) => (
          <Choice key={way} value={way} checked={own.way === way} name={WAYS[way][0]}>{WAYS[way][1]}</Choice>
        ))}
      </fieldset>
      <p className="quiet">Leave a field below empty to use {fallback}.</p>
      <h2>When one carer holds the shift</h2>
      {number('holdMinutes')}
      {number('shortNoticeHoldMinutes')}
      <p className="quiet">If you don’t answer in time, the shift opens again for everyone.</p>
      <h2>When several carers can apply</h2>
      {number('applicationMinutes')}
      {number('maxApplicantsPerShift')}
      <h2>In both cases</h2>
      {number('latestMinutesBeforeStart')}
      {facilityId ? (
        <p>
          {NUMBERS.maxWaitingPerCarer.label}: <strong>{inherited.maxWaitingPerCarer}</strong>.{' '}
          <span className="quiet">This is set for the whole organisation.</span>
        </p>
      ) : number('maxWaitingPerCarer')}
      <div className="buttons"><button type="submit" className="primary" disabled={busy}>Save settings</button></div>
      <p className="quiet">
        {settings.updatedAt ? <>Last changed <Moment at={settings.updatedAt} />.</> : 'Nothing has been changed here yet.'}
      </p>
    </form>
  )
}

function Choice({ value, checked, name, children }: { value: string; checked: boolean; name: string; children: ReactNode }) {
  const hint = useId()
  return (
    <div className="choice">
      <label className="check"><input type="radio" name="way" value={value} defaultChecked={checked} aria-describedby={hint} />{name}</label>
      <p id={hint} className="quiet">{children}</p>
    </div>
  )
}

function NumberField({ name, own, inherited, fallback }: {
  name: NumberName
  own: number | null
  inherited: number
  fallback: string
}) {
  const setting = NUMBERS[name]
  const hint = useId()
  const isTime = setting.show === formatDuration
  const shown = own ?? inherited
  const [unit, setUnit] = useState(isTime && shown >= 120 && shown % 60 === 0 ? 60 : 1)
  const saved = own === null ? '' : inUnit(own, unit)
  const [amount, setAmount] = useState(saved)

  const changeUnit = (next: number) => {
    // A saved time stays the same length. A number that was just typed belongs to the unit chosen after it.
    if (own !== null && amount === saved) setAmount(inUnit(own, next))
    setUnit(next)
  }

  return (
    <div className="stack-tight">
      <div className="amount">
        <label>
          {setting.label}
          <input
            name={name} type="number" inputMode="decimal" aria-describedby={hint}
            step={unit === 60 ? 0.01 : 1} value={amount} onChange={(event) => setAmount(event.target.value)}
          />
        </label>
        {isTime && (
          <label>
            <span className="visually-hidden">{setting.label}: </span>Unit
            <select name={`${name}.unit`} value={unit} onChange={(event) => changeUnit(Number(event.target.value))}>
              <option value={1}>minutes</option>
              <option value={60}>hours</option>
            </select>
          </label>
        )}
      </div>
      <p id={hint} className="quiet">
        From {allowed(setting)}. {fallback.charAt(0).toUpperCase() + fallback.slice(1)} is {setting.show(inherited)}.
      </p>
    </div>
  )
}
