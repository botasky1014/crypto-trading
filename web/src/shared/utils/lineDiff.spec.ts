import { describe, expect, it } from 'vitest'

import { collapse, hasChanges, lineDiff, prettyJson } from './lineDiff'

describe('lineDiff', () => {
  it('keeps common lines and shows a replaced line as removed, then added', () => {
    expect(lineDiff('a\nb\nc', 'a\nx\nc')).toEqual([
      { kind: 'same', text: 'a' },
      { kind: 'removed', text: 'b' },
      { kind: 'added', text: 'x' },
      { kind: 'same', text: 'c' },
    ])
  })

  it('handles added and removed lines at the ends and empty texts', () => {
    expect(lineDiff('', 'a')).toEqual([{ kind: 'added', text: 'a' }])
    expect(lineDiff('a', '')).toEqual([{ kind: 'removed', text: 'a' }])
    expect(lineDiff('a\nb', 'a\nb\nc')).toEqual([
      { kind: 'same', text: 'a' },
      { kind: 'same', text: 'b' },
      { kind: 'added', text: 'c' },
    ])
  })

  it('tells whether anything changed', () => {
    expect(hasChanges(lineDiff('a\nb', 'a\nb'))).toBe(false)
    expect(hasChanges(lineDiff('a', 'b'))).toBe(true)
  })
})

describe('collapse', () => {
  it('keeps the context around changes and counts the unchanged lines left out', () => {
    const before = ['1', '2', '3', '4', '5', '6', '7', '8', '9', '10'].join('\n')
    const after = before.replace('8', 'eight')
    expect(collapse(lineDiff(before, after), 2)).toEqual([
      { kind: 'skipped', count: 5 },
      { kind: 'same', text: '6' },
      { kind: 'same', text: '7' },
      { kind: 'removed', text: '8' },
      { kind: 'added', text: 'eight' },
      { kind: 'same', text: '9' },
      { kind: 'same', text: '10' },
    ])
  })
})

describe('prettyJson', () => {
  it('indents JSON with sorted keys so snapshots diff line by line', () => {
    expect(prettyJson('{"b":1,"a":{"d":2,"c":[{"y":1,"x":2}]}}')).toBe(
      [
        '{',
        '  "a": {',
        '    "c": [',
        '      {',
        '        "x": 2,',
        '        "y": 1',
        '      }',
        '    ],',
        '    "d": 2',
        '  },',
        '  "b": 1',
        '}',
      ].join('\n'),
    )
  })

  it('writes text with line breaks as a block, one line per text line', () => {
    expect(prettyJson('{"md5":"m","content":"a: 1\\nb: 2\\n"}')).toBe(
      ['{', '  "content": |', '    a: 1', '    b: 2', '  "md5": "m"', '}'].join('\n'),
    )
  })

  it('returns other text as it is and null as empty', () => {
    expect(prettyJson('not json')).toBe('not json')
    expect(prettyJson(null)).toBe('')
  })
})
