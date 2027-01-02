// The services speak UTC. People read and type times in their own timezone.

const day = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })
const shortDay = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short' })
const clock = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit' })

export const formatDay = (instant: string) => day.format(new Date(instant))
export const formatClock = (instant: string) => clock.format(new Date(instant))
export const formatUtc = (instant: string) => `${new Date(instant).toISOString().slice(0, 16).replace('T', ' ')} UTC`
export const isPast = (instant: string, now = Date.now()) => new Date(instant).getTime() <= now

export const timeZoneName = () => Intl.DateTimeFormat().resolvedOptions().timeZone

/** "08:00 – 16:00", with the end day added when it differs: "20:00 – 08:00 (Sun 11 Jan)". */
export function formatRange(start: string, end: string) {
  const range = `${formatClock(start)} – ${formatClock(end)}`
  return formatDay(start) === formatDay(end) ? range : `${range} (${shortDay.format(new Date(end)).replace(',', '')})`
}

/** "90 minutes", "12 hours" or "14 days". */
export function formatDuration(minutes: number) {
  if (minutes < 120 || minutes % 60 !== 0) return `${minutes} minutes`
  return minutes > 2880 && minutes % 1440 === 0 ? `${minutes / 1440} days` : `${minutes / 60} hours`
}

const count = (value: number, unit: string) => `${value} ${unit}${value === 1 ? '' : 's'}`

/** "2 days 3 hours", "3 hours 12 minutes" or "less than a minute", rounded down. */
export function formatTimeLeft(until: string, now = Date.now()) {
  const minutes = Math.floor((new Date(until).getTime() - now) / 60_000)
  if (minutes < 1) return 'less than a minute'
  const [days, hours] = [Math.floor(minutes / 1440), Math.floor((minutes % 1440) / 60)]
  const parts = days ? [count(days, 'day'), hours && count(hours, 'hour')]
    : [hours && count(hours, 'hour'), minutes % 60 && count(minutes % 60, 'minute')]
  return parts.filter(Boolean).join(' ')
}

/** Instant to the value of a datetime-local input. */
export function toInput(instant: string) {
  const date = new Date(instant)
  const pad = (value: number) => String(value).padStart(2, '0')
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}`
  )
}

/**
 * Value of a datetime-local input to a UTC instant. An untouched value returns the original instant, because
 * the input drops seconds and sending a rounded time would count as a change.
 */
export function fromInput(value: string, original?: string | null) {
  if (original && toInput(original) === value) return original
  return new Date(value).toISOString()
}
