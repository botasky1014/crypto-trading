/**
 * Design tokens (tokens.css) as `rgba(...)` for canvas libraries (charts), which do not understand
 * every CSS color syntax (the tokens use oklch). Read again when the theme or the price colors
 * change.
 */
export function cssColor(
  variable: string,
  alpha = 1,
  root: HTMLElement = document.documentElement,
): string {
  const value = getComputedStyle(root).getPropertyValue(variable).trim()
  if (!value) return `rgba(0, 0, 0, ${alpha})`
  const canvas = document.createElement('canvas')
  canvas.width = 1
  canvas.height = 1
  const context = canvas.getContext('2d', { willReadFrequently: true })
  if (!context) return value
  context.fillStyle = value
  context.fillRect(0, 0, 1, 1)
  const [r, g, b, a] = context.getImageData(0, 0, 1, 1).data
  return `rgba(${r}, ${g}, ${b}, ${((a ?? 255) / 255) * alpha})`
}
