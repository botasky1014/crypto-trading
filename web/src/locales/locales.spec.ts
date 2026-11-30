import { describe, expect, it } from 'vitest'

import enUS from './en-US.json'
import { detectBrowserLocale, keycloakLocale } from './index'
import zhCN from './zh-CN.json'

type Messages = { [key: string]: string | Messages }

function flatten(messages: Messages, prefix = ''): Map<string, string> {
  const entries = new Map<string, string>()
  for (const [key, value] of Object.entries(messages)) {
    const path = prefix ? `${prefix}.${key}` : key
    if (typeof value === 'string') entries.set(path, value)
    else flatten(value, path).forEach((v, k) => entries.set(k, v))
  }
  return entries
}

const placeholders = (text: string) => [...text.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort()

// Same ranges as scripts/check-no-chinese.sh, written as escapes (code must not contain Chinese).
const CJK = /[\u3400-\u4dbf\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]/

const en = flatten(enUS)
const zh = flatten(zhCN)

describe('locale files', () => {
  it('zh-CN and en-US have exactly the same keys', () => {
    expect([...zh.keys()].sort()).toEqual([...en.keys()].sort())
  })

  it('have no empty texts', () => {
    for (const [key, text] of [...en, ...zh]) expect(text.trim(), key).not.toBe('')
  })

  it('use the same placeholders in both languages', () => {
    for (const [key, text] of en)
      expect(placeholders(zh.get(key) ?? ''), key).toEqual(placeholders(text))
  })

  it('en-US contains no Chinese', () => {
    for (const [key, text] of en) expect(text, key).not.toMatch(CJK)
  })

  it('cover every backend error code of common-core', () => {
    const codes = [
      'BAD_REQUEST',
      'VALIDATION_FAILED',
      'UNSUPPORTED_API_VERSION',
      'UNAUTHORIZED',
      'FORBIDDEN',
      'NOT_FOUND',
      'METHOD_NOT_ALLOWED',
      'NOT_ACCEPTABLE',
      'CONFLICT',
      'PAYLOAD_TOO_LARGE',
      'UNSUPPORTED_MEDIA_TYPE',
      'TOO_MANY_REQUESTS',
      'INTERNAL_ERROR',
      'SERVICE_UNAVAILABLE',
    ]
    for (const code of codes) expect(en.has(`errors.${code}`), code).toBe(true)
  })
})

describe('detectBrowserLocale', () => {
  it('maps any Chinese variant to zh-CN', () => {
    expect(detectBrowserLocale(['zh-TW', 'en'])).toBe('zh-CN')
    expect(detectBrowserLocale(['zh'])).toBe('zh-CN')
  })

  it('takes the first supported language', () => {
    expect(detectBrowserLocale(['fr-FR', 'en-GB', 'zh-CN'])).toBe('en-US')
  })

  it('falls back to English', () => {
    expect(detectBrowserLocale(['fr-FR'])).toBe('en-US')
    expect(detectBrowserLocale([])).toBe('en-US')
  })
})

describe('keycloakLocale', () => {
  it('uses the realm locale codes', () => {
    expect(keycloakLocale('zh-CN')).toBe('zh-CN')
    expect(keycloakLocale('en-US')).toBe('en')
  })
})
