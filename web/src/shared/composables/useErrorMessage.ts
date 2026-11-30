import { useI18n } from 'vue-i18n'

import { ApiError } from '@/shared/api/http'

/**
 * Translates an error for display: `errors.<code>` from the locale files for an API error with a
 * known code; otherwise a generic message with the trace id, so a report can be matched with the
 * server log (design.md 12.4).
 */
export function useErrorMessage() {
  const { t, te } = useI18n()

  return (error: unknown): string => {
    if (!(error instanceof ApiError)) return t('errors.genericNoTrace')
    const key = `errors.${error.code}`
    if (te(key)) return t(key, { traceId: error.traceId ?? '-' })
    return error.traceId
      ? t('errors.generic', { traceId: error.traceId })
      : t('errors.genericNoTrace')
  }
}
