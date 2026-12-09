import type { EquityCurve } from '../api/portfolio'

/** One point of the equity chart: seconds since the epoch and the equity in USD. */
export interface CurvePoint {
  time: number
  value: number
}

/**
 * The chart's points: the snapshots, then the current equity (the live value when known) at the
 * response's time. Times are strictly increasing, as the chart requires; a snapshot at or after
 * the current time is left out. Numbers only for drawing (amounts are shown from the strings).
 */
export function curvePoints(curve: EquityCurve, liveEquity?: string): CurvePoint[] {
  const now = Math.floor(Date.parse(curve.current.time) / 1000)
  const points = curve.points
    .map((point) => ({
      time: Math.floor(Date.parse(point.time) / 1000),
      value: Number(point.equity),
    }))
    .filter((point) => point.time < now)
  points.push({ time: now, value: Number(liveEquity ?? curve.current.equity) })
  return points
}
