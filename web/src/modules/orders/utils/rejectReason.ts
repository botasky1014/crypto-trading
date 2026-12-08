import { useI18n } from 'vue-i18n'

/**
 * Text of a reject reason code (design.md 12.4): `orders.rejectReasons.<code>` for a risk rule
 * (R01 ...), order's own reasons and ledger's error codes; `ALPACA_<http status>` for Alpaca's
 * refusals; anything else shows the code itself.
 */
export function useRejectReason() {
  const { t, te } = useI18n()
  return (code: string | null | undefined): string => {
    if (!code) return t('orders.rejectReasons.unknown', { code: '-' })
    const key = `orders.rejectReasons.${code}`
    if (te(key)) return t(key)
    const alpaca = /^ALPACA_(\d{3})$/.exec(code)
    if (alpaca) return t('orders.rejectReasons.alpacaStatus', { status: alpaca[1] })
    return t('orders.rejectReasons.unknown', { code })
  }
}
