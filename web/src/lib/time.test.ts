import { expect, test } from 'vitest'
import { formatDuration, formatRange, fromInput, toInput } from './time'

test('converts between UTC and local time on both sides of a clock change', () => {
  expect(toInput('2026-01-10T08:00:00Z')).toBe('2026-01-10T08:00')
  expect(toInput('2026-07-10T08:00:00Z')).toBe('2026-07-10T09:00')
  expect(fromInput('2026-07-10T09:00')).toBe('2026-07-10T08:00:00.000Z')
})

test('an untouched time keeps its exact original value', () => {
  expect(fromInput('2026-07-10T09:00', '2026-07-10T08:00:12.345678Z')).toBe('2026-07-10T08:00:12.345678Z')
  expect(fromInput('2026-07-10T09:01', '2026-07-10T08:00:12Z')).toBe('2026-07-10T08:01:00.000Z')
})

test('a night shift shows the day it ends', () => {
  expect(formatRange('2026-01-10T20:00:00Z', '2026-01-11T08:00:00Z')).toBe('20:00 – 08:00 (Sun 11 Jan)')
})

test('durations read naturally and never round', () => {
  expect([15, 60, 90, 120, 150, 720, 2880, 20160].map(formatDuration)).toEqual([
    '15 minutes', '60 minutes', '90 minutes', '2 hours', '150 minutes', '12 hours', '48 hours', '14 days',
  ])
})
