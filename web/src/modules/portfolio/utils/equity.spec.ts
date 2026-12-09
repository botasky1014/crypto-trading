import { describe, expect, it } from 'vitest'

import { curvePoints } from './equity'

const CURVE = {
  range: '1d',
  points: [
    { time: '2026-12-09T08:00:00Z', equity: '1000' },
    { time: '2026-12-09T09:00:00Z', equity: '990.5' },
    { time: '2026-12-09T10:00:00Z', equity: '995' },
  ],
  current: { time: '2026-12-09T10:00:00Z', equity: '1001.25' },
}

describe('curvePoints', () => {
  it('ends with the current equity, the live value when there is one', () => {
    const seconds = (iso: string) => Date.parse(iso) / 1000

    expect(curvePoints(CURVE)).toEqual([
      { time: seconds('2026-12-09T08:00:00Z'), value: 1000 },
      { time: seconds('2026-12-09T09:00:00Z'), value: 990.5 },
      // The snapshot at the current time gives way to the current value.
      { time: seconds('2026-12-09T10:00:00Z'), value: 1001.25 },
    ])
    expect(curvePoints(CURVE, '1010').at(-1)).toEqual({
      time: seconds('2026-12-09T10:00:00Z'),
      value: 1010,
    })
  })

  it('is the current point alone without snapshots', () => {
    expect(curvePoints({ ...CURVE, points: [] })).toHaveLength(1)
  })
})
