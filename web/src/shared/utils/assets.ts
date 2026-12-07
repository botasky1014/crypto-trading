/** Orders assets for display: USD first, then by name. */
export function compareAssets(a: string, b: string): number {
  if (a === b) return 0
  if (a === 'USD') return -1
  if (b === 'USD') return 1
  return a.localeCompare(b)
}
