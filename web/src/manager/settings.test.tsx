import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, test } from 'vitest'
import type { ShiftRules, ShiftSettings } from '../api/types'
import type { Persona } from '../auth/session'
import { carer, FACILITY_ID, fakeApi, manager, noAnswer, refused, show } from '../test/support'

const standard: ShiftRules = {
  way: 'HOLD', holdMinutes: 720, shortNoticeHoldMinutes: 60, applicationMinutes: 2880, latestMinutesBeforeStart: 15,
  maxApplicantsPerShift: 20, maxWaitingPerCarer: 1,
}
const nothing: ShiftSettings['own'] = {
  way: null, holdMinutes: null, shortNoticeHoldMinutes: null, applicationMinutes: null, latestMinutesBeforeStart: null,
  maxApplicantsPerShift: null, maxWaitingPerCarer: null,
}
const settings = (changes: Partial<ShiftSettings> = {}): ShiftSettings => ({
  facilityId: FACILITY_ID, version: null, own: nothing, inherited: standard, effective: standard, updatedAt: null, ...changes,
})
const admin: Persona = { ...manager, role: 'ORG_ADMIN' }

const HOLD = 'How long a carer holds a shift'
const SHORT_NOTICE = 'How long, when the shift starts within 24 hours'
const LATEST = 'Latest moment to ask, before the shift starts'
const withoutNulls = (own: ShiftSettings['own']) => Object.fromEntries(Object.entries(own).filter(([, value]) => value !== null))
const field = (name: string) => screen.getByRole<HTMLInputElement>('spinbutton', { name })
const unitOf = (name: string) => screen.getByRole('combobox', { name: (found) => found.startsWith(`${name}: Unit`) || found.startsWith(`${name}:Unit`) })
const save = () => userEvent.click(screen.getByRole('button', { name: 'Save settings' }))

test('a manager changes how carers take shifts at their own care home', async () => {
  const api = fakeApi({ shiftSettings: async () => settings() })
  api.saveShiftSettings.mockResolvedValue(settings({ version: 0 }))
  show('/settings', manager, api)
  const inherit = await screen.findByRole<HTMLInputElement>('radio', { name: 'Use the organisation’s setting' })
  expect(inherit.checked).toBe(true)
  expect(screen.queryByLabelText('Settings for')).toBeNull()
  expect(screen.queryByRole('spinbutton', { name: 'Requests a carer can have waiting at once' })).toBeNull()

  await userEvent.click(screen.getByRole('radio', { name: 'Several carers can apply' }))
  await userEvent.type(field('How long an application waits for an answer'), '24')
  await save()
  await screen.findByText(/^Saved\./)
  expect(api.saveShiftSettings).toHaveBeenCalledWith(FACILITY_ID, { way: 'APPLY', applicationMinutes: 1440, version: undefined })
})

test('saving keeps every value that is set, in the unit it is shown in', async () => {
  const own = { ...nothing, way: 'OFF' as const, holdMinutes: 90, applicationMinutes: 20160, maxApplicantsPerShift: 5 }
  const api = fakeApi({ shiftSettings: async () => settings({ version: 3, own }) })
  api.saveShiftSettings.mockResolvedValue(settings({ version: 4, own }))
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  expect(field(HOLD).value).toBe('90')
  expect(field('How long an application waits for an answer').value).toBe('336')
  await save()
  await screen.findByText(/^Saved\./)
  expect(api.saveShiftSettings).toHaveBeenCalledWith(FACILITY_ID, {
    way: 'OFF', holdMinutes: 90, applicationMinutes: 20160, maxApplicantsPerShift: 5, version: 3,
  })
})

test('emptying a field goes back to the inherited value', async () => {
  const api = fakeApi({ shiftSettings: async () => settings({ version: 1, own: { ...nothing, holdMinutes: 240 } }) })
  api.saveShiftSettings.mockResolvedValue(settings({ version: 2 }))
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  expect(field(HOLD).value).toBe('4')
  await userEvent.clear(field(HOLD))
  await save()
  await waitFor(() => expect(api.saveShiftSettings).toHaveBeenCalledWith(FACILITY_ID, { way: undefined, version: 1 }))
})

test('an administrator sets the defaults for the organisation, or one care home', async () => {
  const api = fakeApi({ shiftSettings: async (facilityId) => settings({ facilityId: facilityId ?? null }) })
  api.saveShiftSettings.mockResolvedValue(settings({ facilityId: null, version: 0 }))
  show('/settings', admin, api)
  await userEvent.type(await screen.findByRole('spinbutton', { name: 'Requests a carer can have waiting at once' }), '3')
  await save()
  await screen.findByText(/^Saved\./)
  expect(api.saveShiftSettings).toHaveBeenCalledWith(undefined, { way: undefined, maxWaitingPerCarer: 3, version: undefined })

  await userEvent.selectOptions(screen.getByLabelText('Settings for'), FACILITY_ID)
  expect(await screen.findByText('This is set for the whole organisation.')).toBeTruthy()
  expect(api.shiftSettings).toHaveBeenLastCalledWith(FACILITY_ID)
  expect(screen.queryByText(/^Saved\./)).toBeNull()
})

test('a value outside the limits is explained in plain words, and what was typed stays', async () => {
  const api = fakeApi({ shiftSettings: async () => settings() })
  api.saveShiftSettings.mockRejectedValue(refused(400, {
    title: 'Validation Failed', detail: 'Request validation failed',
    errors: [{ field: 'holdMinutes', message: 'holdMinutes must be between 15 and 2880' }],
  }))
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  await userEvent.type(field(HOLD), '100')
  await save()
  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toContain('How long a carer holds a shift: choose from 15 minutes to 48 hours.')
  expect(alert.textContent).not.toContain('holdMinutes')
  await waitFor(() => expect(api.shiftSettings).toHaveBeenCalledTimes(2))
  expect(field(HOLD).value).toBe('100')
})

test('changing the unit keeps the length of time that is saved', async () => {
  const own = { ...nothing, holdMinutes: 240, latestMinutesBeforeStart: 15, shortNoticeHoldMinutes: 50 }
  const api = fakeApi({ shiftSettings: async () => settings({ version: 1, own }) })
  api.saveShiftSettings.mockResolvedValue(settings({ version: 2, own }))
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  const unit = (name: string, value: string) => userEvent.selectOptions(unitOf(name), value)
  await unit(HOLD, 'minutes')
  expect(field(HOLD).value).toBe('240')
  await unit(LATEST, 'hours')
  expect(field(LATEST).value).toBe('0.25')
  await unit(SHORT_NOTICE, 'hours')
  expect(field(SHORT_NOTICE).value).toBe('0.83')
  await save()
  await screen.findByText(/^Saved\./)
  expect(api.saveShiftSettings).toHaveBeenCalledWith(FACILITY_ID, { way: undefined, ...withoutNulls(own), version: 1 })
})

test('a number that was just typed stays when the unit is chosen after it', async () => {
  const api = fakeApi({ shiftSettings: async () => settings({ own: { ...nothing, latestMinutesBeforeStart: 15 } }) })
  api.saveShiftSettings.mockResolvedValue(settings({ version: 0 }))
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  await userEvent.clear(field(LATEST))
  await userEvent.type(field(LATEST), '2')
  await userEvent.selectOptions(unitOf(LATEST), 'hours')
  expect(field(LATEST).value).toBe('2')
  await userEvent.type(field(SHORT_NOTICE), '3')
  await userEvent.selectOptions(unitOf(SHORT_NOTICE), 'hours')
  await userEvent.selectOptions(unitOf(HOLD), 'minutes')
  expect(field(HOLD).value).toBe('')
  await save()
  await screen.findByText(/^Saved\./)
  expect(api.saveShiftSettings).toHaveBeenCalledWith(FACILITY_ID, {
    way: undefined, latestMinutesBeforeStart: 120, shortNoticeHoldMinutes: 180, version: undefined,
  })
})

test.each([
  ['holdMinutes is out of integer range', 'How long a carer holds a shift: choose from 15 minutes to 48 hours.'],
  ['Malformed request', 'Check that every value is within the limits shown below its field.'],
])('a refusal without a list of errors is in plain words too: %s', async (detail, expected) => {
  const api = fakeApi({ shiftSettings: async () => settings() })
  api.saveShiftSettings.mockRejectedValue(refused(400, { title: 'Bad Request', detail }))
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  await save()
  const alert = await screen.findByRole('alert')
  expect(alert.textContent).toContain(expected)
  expect(alert.textContent).not.toContain(detail)
})

test('when someone else saved first, the page says so and shows their settings', async () => {
  const api = fakeApi()
  api.shiftSettings.mockResolvedValueOnce(settings({ version: 1 }))
    .mockResolvedValue(settings({ version: 2, own: { ...nothing, way: 'APPLY' } }))
  api.saveShiftSettings.mockRejectedValue(refused(409, { title: 'Conflict', detail: 'read them again before saving' }))
  show('/settings', manager, api)
  await userEvent.click(await screen.findByRole('radio', { name: 'Invitation only' }))
  await save()
  expect((await screen.findByRole('alert')).textContent).toContain('Someone else changed these settings')
  await waitFor(() => expect(screen.getByRole<HTMLInputElement>('radio', { name: 'Several carers can apply' }).checked).toBe(true))
})

test('after no answer, the page shows what is saved and not what was typed', async () => {
  const api = fakeApi({ shiftSettings: async () => settings({ version: 1 }) })
  api.saveShiftSettings.mockRejectedValue(noAnswer())
  show('/settings', manager, api)
  await screen.findByRole('button', { name: 'Save settings' })
  await userEvent.type(field(HOLD), '5')
  await save()
  expect((await screen.findByRole('alert')).textContent).toContain("We don't know if that worked")
  await waitFor(() => expect(field(HOLD).value).toBe(''))
  expect(screen.queryByText(/^Saved\./)).toBeNull()
})

test('an outage is not shown as settings', async () => {
  show('/settings', manager, fakeApi({ shiftSettings: () => Promise.reject(refused(503)) }))
  expect(await screen.findByText('Temporarily unavailable')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Save settings' })).toBeNull()
})

test('a carer has no settings page', async () => {
  const api = fakeApi()
  show('/settings', carer, api)
  expect(await screen.findByRole('heading', { name: 'My shifts' })).toBeTruthy()
  expect(api.shiftSettings).not.toHaveBeenCalled()
})
