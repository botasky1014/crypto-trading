import { describe, expect, it } from 'vitest'

import { ApiError } from '@/shared/api/http'

import { fieldsOf, initialValues, paramErrors, paramsOf, validate } from './paramsForm'

const DECIMAL = '^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$'

/** The MA_CROSS schema as strategy serves it. */
const MA_CROSS = {
  $schema: 'https://json-schema.org/draft/2020-12/schema',
  type: 'object',
  additionalProperties: false,
  required: ['timeframe', 'fastPeriod', 'slowPeriod', 'amount'],
  properties: {
    timeframe: { type: 'string', enum: ['1m', '5m', '15m', '1h', '1d'] },
    fastPeriod: { type: 'integer', minimum: 2, maximum: 50 },
    slowPeriod: { type: 'integer', minimum: 3, maximum: 200 },
    amount: { type: 'string', pattern: DECIMAL },
  },
}

describe('paramsForm', () => {
  const fields = fieldsOf(MA_CROSS)

  it('turns the schema into fields in its order', () => {
    expect(fields).toEqual([
      {
        name: 'timeframe',
        kind: 'choice',
        options: ['1m', '5m', '15m', '1h', '1d'],
        required: true,
      },
      { name: 'fastPeriod', kind: 'integer', min: 2, max: 50, required: true },
      { name: 'slowPeriod', kind: 'integer', min: 3, max: 200, required: true },
      { name: 'amount', kind: 'decimal', pattern: DECIMAL, required: true },
    ])
    expect(initialValues(fields)).toEqual({
      timeframe: '1m',
      fastPeriod: '',
      slowPeriod: '',
      amount: '',
    })
  })

  it('checks what the schema says', () => {
    expect(
      validate(fields, { timeframe: '1h', fastPeriod: '1', slowPeriod: '2.5', amount: '' }),
    ).toEqual({
      fastPeriod: { rule: 'minimum', min: 2, max: 50 },
      slowPeriod: { rule: 'integer', min: 3, max: 200 },
      amount: { rule: 'required' },
    })
    expect(
      validate(fields, { timeframe: '1h', fastPeriod: '5', slowPeriod: '201', amount: '-1' }),
    ).toEqual({
      slowPeriod: { rule: 'maximum', min: 3, max: 200 },
      amount: { rule: 'pattern' },
    })
    expect(
      validate(fields, { timeframe: '1h', fastPeriod: '5', slowPeriod: '20', amount: '25.5' }),
    ).toEqual({})
  })

  it('sends integers as numbers and decimals as the strings typed', () => {
    expect(
      paramsOf(fields, { timeframe: '1h', fastPeriod: ' 5 ', slowPeriod: '20', amount: '25.50' }),
    ).toEqual({ timeframe: '1h', fastPeriod: 5, slowPeriod: 20, amount: '25.50' })
  })

  it("reads the server's field errors, first rule per field", () => {
    const error = new ApiError(400, 'INVALID_STRATEGY_PARAMS', 't', 'invalid', {
      errors: [
        { field: 'slowPeriod', rule: 'greaterThanFast' },
        { field: 'amount', rule: 'minNotional' },
        { field: 'amount', rule: 'maxNotional' },
      ],
    })

    expect(paramErrors(error, fields)).toEqual({
      slowPeriod: { rule: 'greaterThanFast', min: 3, max: 200 },
      amount: { rule: 'minNotional' },
    })
    expect(paramErrors(new ApiError(400, 'SYMBOL_NOT_TRADABLE'), fields)).toBeNull()
  })
})
