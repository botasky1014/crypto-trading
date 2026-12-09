import { useI18n } from 'vue-i18n'

import type { FieldError, ParamField } from './paramsForm'

/**
 * Texts of strategy parameters: the field's label (with the pair's base / quote asset as its
 * unit), a value as shown (a choice's option label), and a field error's message.
 */
export function useParamText() {
  const { t, te } = useI18n()

  function assets(symbol: string) {
    const [base = symbol, quote = 'USD'] = symbol.split('/')
    return { base, quote }
  }

  function label(name: string, symbol: string): string {
    const key = `strategies.params.${name}`
    return te(key) ? t(key, assets(symbol)) : name
  }

  function value(field: ParamField | undefined, raw: unknown): string {
    const text = String(raw ?? '')
    if (field?.kind !== 'choice') return text
    const key = `strategies.options.${text}`
    return te(key) ? t(key) : text
  }

  function error(problem: FieldError): string {
    const key = `strategies.rules.${problem.rule}`
    return te(key) ? t(key, { min: problem.min ?? '', max: problem.max ?? '' }) : problem.rule
  }

  return { label, value, error }
}
