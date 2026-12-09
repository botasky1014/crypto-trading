/** One line of a diff: kept, added in the new text, or removed from the old one. */
export interface DiffLine {
  kind: 'same' | 'added' | 'removed'
  text: string
}

/**
 * Line diff of two texts (longest common subsequence), in the order a reader expects: removed
 * lines before the added ones that replace them. Used for config edits (P6-T09) and the before /
 * after of audit records; the texts are small (a few hundred lines), so O(n·m) is fine.
 */
export function lineDiff(before: string, after: string): DiffLine[] {
  const a = before === '' ? [] : before.split('\n')
  const b = after === '' ? [] : after.split('\n')
  // lcs[i][j]: length of the longest common subsequence of a[i..] and b[j..].
  const lcs: number[][] = Array.from({ length: a.length + 1 }, () =>
    new Array<number>(b.length + 1).fill(0),
  )
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      lcs[i]![j] =
        a[i] === b[j] ? lcs[i + 1]![j + 1]! + 1 : Math.max(lcs[i + 1]![j]!, lcs[i]![j + 1]!)
    }
  }
  const lines: DiffLine[] = []
  let i = 0
  let j = 0
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) {
      lines.push({ kind: 'same', text: a[i]! })
      i++
      j++
    } else if (lcs[i + 1]![j]! >= lcs[i]![j + 1]!) {
      lines.push({ kind: 'removed', text: a[i]! })
      i++
    } else {
      lines.push({ kind: 'added', text: b[j]! })
      j++
    }
  }
  for (; i < a.length; i++) lines.push({ kind: 'removed', text: a[i]! })
  for (; j < b.length; j++) lines.push({ kind: 'added', text: b[j]! })
  return lines
}

/** Whether the diff changes anything. */
export function hasChanges(lines: DiffLine[]): boolean {
  return lines.some((line) => line.kind !== 'same')
}

/**
 * A JSON snapshot as indented lines with sorted keys, so two snapshots diff line by line. A string
 * with line breaks (a config's YAML) is written as a block, one line per text line after `|`, so
 * the diff shows which of its lines changed. Text that is not JSON is returned as it is; `null`
 * (no snapshot) becomes an empty text.
 */
export function prettyJson(text: string | null | undefined): string {
  if (text == null || text === '') return ''
  let value: unknown
  try {
    value = JSON.parse(text)
  } catch {
    return text
  }
  return render(value, '').join('\n')
}

function render(value: unknown, indent: string): string[] {
  const inner = `${indent}  `
  if (typeof value === 'string' && value.includes('\n')) {
    return [
      '|',
      ...value
        .replace(/\n$/, '')
        .split('\n')
        .map((line) => `${inner}${line}`),
    ]
  }
  if (Array.isArray(value)) {
    if (value.length === 0) return ['[]']
    return [
      '[',
      ...entries(
        value.map((item) => render(item, inner)),
        inner,
      ),
      `${indent}]`,
    ]
  }
  if (value !== null && typeof value === 'object') {
    const record = value as Record<string, unknown>
    const keys = Object.keys(record).sort()
    if (keys.length === 0) return ['{}']
    const items = keys.map((key) => {
      const [first, ...rest] = render(record[key], inner)
      return [`${JSON.stringify(key)}: ${first}`, ...rest]
    })
    return ['{', ...entries(items, inner), `${indent}}`]
  }
  return [JSON.stringify(value)]
}

/**
 * The items of an object or array, the first line of each indented, separated by commas (not
 * after a text block, where the comma would read as part of the text).
 */
function entries(items: string[][], indent: string): string[] {
  return items.flatMap((lines, index) => {
    const out = [`${indent}${lines[0]}`, ...lines.slice(1)]
    const block = lines[0] === '|' || lines[0]!.endsWith(': |')
    if (index < items.length - 1 && !block) out[out.length - 1] += ','
    return out
  })
}

/** Unchanged lines left out of a collapsed diff. */
export interface SkippedLines {
  kind: 'skipped'
  count: number
}

/**
 * The diff with only `context` unchanged lines kept around each change; longer unchanged
 * stretches become one "skipped" entry, so a small change in a long config stays in view.
 */
export function collapse(lines: DiffLine[], context = 3): (DiffLine | SkippedLines)[] {
  const keep = lines.map(() => false)
  lines.forEach((line, index) => {
    if (line.kind === 'same') return
    for (
      let i = Math.max(0, index - context);
      i <= Math.min(lines.length - 1, index + context);
      i++
    ) {
      keep[i] = true
    }
  })
  const out: (DiffLine | SkippedLines)[] = []
  let skipped = 0
  lines.forEach((line, index) => {
    if (keep[index]) {
      if (skipped > 0) out.push({ kind: 'skipped', count: skipped })
      skipped = 0
      out.push(line)
    } else {
      skipped += 1
    }
  })
  if (skipped > 0) out.push({ kind: 'skipped', count: skipped })
  return out
}
