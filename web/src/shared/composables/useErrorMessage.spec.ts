import { mount } from '@vue/test-utils'
import zhCN from '@/locales/zh-CN.json'
import { describe, expect, it } from 'vitest'
import { defineComponent } from 'vue'

import { type AppLocale, createAppI18n } from '@/locales'
import { ApiError } from '@/shared/api/http'

import { useErrorMessage } from './useErrorMessage'

function translate(error: unknown, locale: AppLocale = 'en-US'): string {
  let result = ''
  const Probe = defineComponent({
    setup() {
      result = useErrorMessage()(error)
      return () => null
    },
  })
  mount(Probe, { global: { plugins: [createAppI18n(locale)] } })
  return result
}

describe('useErrorMessage', () => {
  it('translates a known code', () => {
    const error = new ApiError(429, 'TOO_MANY_REQUESTS')
    expect(translate(error)).toBe('Too many requests. Please wait a moment and try again.')
    expect(translate(error, 'zh-CN')).toBe(zhCN.errors.TOO_MANY_REQUESTS)
  })

  it('puts the trace id into messages that show it', () => {
    expect(translate(new ApiError(500, 'INTERNAL_ERROR', 'trace-9'))).toContain('trace-9')
  })

  it('falls back to a generic message with the trace id for unknown codes', () => {
    expect(translate(new ApiError(409, 'SOMETHING_NEW', 'trace-7'))).toBe(
      'An unexpected error occurred. Reference: trace-7',
    )
    expect(translate(new ApiError(409, 'SOMETHING_NEW'))).toBe('An unexpected error occurred.')
  })

  it('uses the generic message for non-API errors', () => {
    expect(translate(new Error('boom'), 'zh-CN')).toBe(zhCN.errors.genericNoTrace)
  })
})
