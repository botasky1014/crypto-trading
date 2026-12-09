import { ApiError } from '@/shared/api/http'

/**
 * The create form is built from the type's parameter JSON Schema (`GET /api/strategies/types`,
 * design.md 5.7.2): every property becomes a field, in the schema's order. Only what the three
 * built-in schemas use is understood: `enum` (a choice), `integer` with `minimum` / `maximum`, and
 * strings with a decimal `pattern` (amounts, prices, quantities: sent as strings). The schema's
 * checks run in the browser too; the rules it cannot express come back from the server as
 * `errors` (field, rule) and are shown at their field.
 */
export type ParamField =
  | { name: string; kind: 'choice'; options: string[]; required: boolean }
  | { name: string; kind: 'integer'; min?: number; max?: number; required: boolean }
  | { name: string; kind: 'decimal'; pattern?: string; required: boolean }

/** A field's problem: the rule (schema keyword or server rule) and its bounds for the message. */
export interface FieldError {
  rule: string
  min?: number
  max?: number
}

type Schema = {
  properties?: Record<string, Record<string, unknown>>
  required?: string[]
}

export function fieldsOf(schema: Record<string, unknown>): ParamField[] {
  const { properties = {}, required = [] } = schema as Schema
  return Object.entries(properties).map(([name, property]): ParamField => {
    const isRequired = required.includes(name)
    if (Array.isArray(property.enum)) {
      return { name, kind: 'choice', options: property.enum.map(String), required: isRequired }
    }
    if (property.type === 'integer') {
      return {
        name,
        kind: 'integer',
        min: typeof property.minimum === 'number' ? property.minimum : undefined,
        max: typeof property.maximum === 'number' ? property.maximum : undefined,
        required: isRequired,
      }
    }
    return {
      name,
      kind: 'decimal',
      pattern: typeof property.pattern === 'string' ? property.pattern : undefined,
      required: isRequired,
    }
  })
}

/** Starting values: the first option of a choice, empty otherwise. */
export function initialValues(fields: ParamField[]): Record<string, string> {
  return Object.fromEntries(
    fields.map((field) => [field.name, field.kind === 'choice' ? (field.options[0] ?? '') : '']),
  )
}

/** The schema's checks on the form's text values; an empty result means valid. */
export function validate(
  fields: ParamField[],
  values: Record<string, string>,
): Record<string, FieldError> {
  const errors: Record<string, FieldError> = {}
  for (const field of fields) {
    const value = (values[field.name] ?? '').trim()
    if (value === '') {
      if (field.required) errors[field.name] = { rule: 'required' }
      continue
    }
    switch (field.kind) {
      case 'choice':
        if (!field.options.includes(value)) errors[field.name] = { rule: 'enum' }
        break
      case 'integer': {
        const range = { min: field.min, max: field.max }
        if (!/^-?\d+$/.test(value)) errors[field.name] = { rule: 'integer', ...range }
        else if (field.min !== undefined && Number(value) < field.min)
          errors[field.name] = { rule: 'minimum', ...range }
        else if (field.max !== undefined && Number(value) > field.max)
          errors[field.name] = { rule: 'maximum', ...range }
        break
      }
      case 'decimal':
        if (field.pattern !== undefined && !new RegExp(field.pattern).test(value))
          errors[field.name] = { rule: 'pattern' }
        break
    }
  }
  return errors
}

/** The request's `params`: integers as numbers, the rest as the strings typed. */
export function paramsOf(
  fields: ParamField[],
  values: Record<string, string>,
): Record<string, string | number> {
  const params: Record<string, string | number> = {}
  for (const field of fields) {
    const value = (values[field.name] ?? '').trim()
    if (value === '') continue
    params[field.name] = field.kind === 'integer' ? Number(value) : value
  }
  return params
}

/**
 * The field errors of a 400 INVALID_STRATEGY_PARAMS (first rule per field); null for any other
 * error. Bounds of an integer field are added so its message can name them.
 */
export function paramErrors(
  error: unknown,
  fields: ParamField[],
): Record<string, FieldError> | null {
  if (!(error instanceof ApiError) || error.code !== 'INVALID_STRATEGY_PARAMS') return null
  const list = error.properties.errors
  const result: Record<string, FieldError> = {}
  if (!Array.isArray(list)) return result
  for (const item of list as { field?: unknown; rule?: unknown }[]) {
    if (typeof item.field !== 'string' || typeof item.rule !== 'string') continue
    if (result[item.field]) continue
    const field = fields.find((candidate) => candidate.name === item.field)
    result[item.field] =
      field?.kind === 'integer'
        ? { rule: item.rule, min: field.min, max: field.max }
        : { rule: item.rule }
  }
  return result
}
