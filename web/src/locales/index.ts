import { createI18n } from 'vue-i18n'

import enUS from './en-US.json'
import zhCN from './zh-CN.json'

/** UI languages (design.md 12.4); the tags are also the values stored in the user's preferences. */
export const SUPPORTED_LOCALES = ['zh-CN', 'en-US'] as const
export type AppLocale = (typeof SUPPORTED_LOCALES)[number]

export const FALLBACK_LOCALE: AppLocale = 'en-US'

export type MessageSchema = typeof enUS

/** First supported language in the browser's list; any Chinese variant maps to zh-CN. */
export function detectBrowserLocale(languages: readonly string[]): AppLocale {
  for (const language of languages) {
    const tag = language.toLowerCase()
    if (tag.startsWith('zh')) return 'zh-CN'
    if (tag.startsWith('en')) return 'en-US'
  }
  return FALLBACK_LOCALE
}

/** Keycloak's language codes for the login pages (realm locales `en`, `zh-CN`). */
export function keycloakLocale(locale: AppLocale): string {
  return locale === 'zh-CN' ? 'zh-CN' : 'en'
}

export function createAppI18n(locale: AppLocale = detectBrowserLocale(navigator.languages)) {
  return createI18n<[MessageSchema], AppLocale, false>({
    legacy: false,
    locale,
    fallbackLocale: FALLBACK_LOCALE,
    messages: { 'en-US': enUS, 'zh-CN': zhCN },
    // A missing key is a bug caught by the key parity test and ESLint, not something to warn
    // about at runtime for errors.<code> lookups (those check te() first).
    missingWarn: false,
    fallbackWarn: false,
  })
}

export type AppI18n = ReturnType<typeof createAppI18n>
