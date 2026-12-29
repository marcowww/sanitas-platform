export interface TestOrganisation {
  organisationId: string
  facilityIds: string[]
}

const STORAGE_KEY = 'sanitas.dev-organisations'
const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i
const isUuid = (value: unknown): value is string => typeof value === 'string' && UUID.test(value)

/** Reads the organisations from a generate-synthetic-data.py manifest. Everything else in it is ignored. */
export function parseManifest(text: string): TestOrganisation[] {
  let organisations: unknown
  try {
    organisations = (JSON.parse(text) as { organisations?: unknown } | null)?.organisations
  } catch {
    throw new Error('This file is not JSON.')
  }
  if (!Array.isArray(organisations) || organisations.length === 0) {
    throw new Error('This file has no organisations. Use the file written by generate-synthetic-data.py --output.')
  }
  return organisations.map((entry: Partial<TestOrganisation> | null) => {
    const facilityIds = entry?.facilityIds
    if (!isUuid(entry?.organisationId) || !Array.isArray(facilityIds) || !facilityIds.every(isUuid)) {
      throw new Error('An organisation in this file has a missing or invalid ID.')
    }
    return { organisationId: entry.organisationId, facilityIds }
  })
}

export function rememberTestData(organisations: TestOrganisation[]) {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(organisations))
}

export function recallTestData(): TestOrganisation[] {
  try {
    return parseManifest(`{"organisations":${localStorage.getItem(STORAGE_KEY)}}`)
  } catch {
    return []
  }
}
