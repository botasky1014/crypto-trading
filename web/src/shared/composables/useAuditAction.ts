import { useI18n } from 'vue-i18n'

/**
 * The name of an audit action (design.md 5.9.1) in the UI language, `audit.actions.<CODE>`; an
 * action without a text (a new one) is shown as its code.
 */
export function useAuditAction() {
  const { t, te } = useI18n()
  return (code: string) => (te(`audit.actions.${code}`) ? t(`audit.actions.${code}`) : code)
}
