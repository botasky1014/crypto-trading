import { useAssetsQuery } from '@/modules/market/api/market'
import { sizeDigits } from '@/shared/utils/decimal'

/** Fraction digits of a USD amount. */
export const USD_DIGITS = 2
/** Fraction digits of a crypto amount whose pair is unknown (at most 8, like quantities). */
const FALLBACK_DIGITS = 8

/**
 * Fraction digits to show an asset's balance with (design.md 12.3, truncated to the asset's
 * precision): cents for USD, the quantity increment of `<asset>/USD` for crypto (`GET /api/assets`).
 */
export function useAssetDigits() {
  const assets = useAssetsQuery()
  return (asset: string): number => {
    if (asset === 'USD') return USD_DIGITS
    const pair = assets.data.value?.find((item) => item.symbol === `${asset}/USD`)
    return pair ? sizeDigits(pair.qtyIncrement) : FALLBACK_DIGITS
  }
}
