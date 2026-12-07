/**
 * Time labels of the candle chart. Lightweight Charts shows UTC; the page shows local time like the
 * rest of the UI. Daily candles start at 00:00 UTC (as the server buckets them), so their date is
 * shown in UTC, or the candle of 7 December would read 6 December west of Greenwich.
 */

/** Lightweight Charts' TickMarkType (a const enum, so not importable here). */
const YEAR = 0
const MONTH = 1
const DAY_OF_MONTH = 2
const TIME_WITH_SECONDS = 4

export function tickLabel(
  seconds: number,
  tickMarkType: number,
  locale: string,
  daily: boolean,
): string {
  const date = new Date(seconds * 1000)
  const timeZone = daily ? 'UTC' : undefined
  const options: Intl.DateTimeFormatOptions =
    tickMarkType === YEAR
      ? { year: 'numeric' }
      : tickMarkType === MONTH
        ? { month: 'short' }
        : tickMarkType === DAY_OF_MONTH
          ? { month: 'short', day: 'numeric' }
          : {
              hour: '2-digit',
              minute: '2-digit',
              second: tickMarkType === TIME_WITH_SECONDS ? '2-digit' : undefined,
              hourCycle: 'h23',
            }
  return new Intl.DateTimeFormat(locale, { ...options, timeZone }).format(date)
}

/** The crosshair label: date and time, or the date only for daily candles. */
export function crosshairLabel(seconds: number, locale: string, daily: boolean): string {
  const date = new Date(seconds * 1000)
  return new Intl.DateTimeFormat(
    locale,
    daily
      ? { dateStyle: 'medium', timeZone: 'UTC' }
      : { dateStyle: 'medium', timeStyle: 'short', hourCycle: 'h23' },
  ).format(date)
}
