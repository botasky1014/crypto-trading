<script setup lang="ts">
import { computed, ref, watch } from 'vue'

import { useAssetsQuery } from '@/modules/market/api/market'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/components/ui/dialog'
import { Input } from '@/shared/components/ui/input'
import { Label } from '@/shared/components/ui/label'

import { type Strategy, type StrategyType, useCreateStrategy } from '../api/strategies'
import {
  type FieldError,
  type ParamField,
  initialValues,
  paramErrors,
  paramsOf,
  validate,
} from '../utils/paramsForm'
import { useParamText } from '../utils/paramText'

/**
 * Creating a strategy (P7-T10): type, pair, then the type's parameters as its JSON Schema
 * describes them. Errors are shown at their field: the schema's checks before sending, the rules
 * only the server knows (the pair's minimums, price steps) from its answer.
 */
const props = defineProps<{
  /** Fields of each type, in the order the server lists the types. */
  fields: Partial<Record<StrategyType, ParamField[]>>
}>()
const open = defineModel<boolean>('open', { required: true })
const emit = defineEmits<{ created: [strategy: Strategy] }>()

const text = useParamText()
const assets = useAssetsQuery()
const create = useCreateStrategy()

const types = computed(() => Object.keys(props.fields) as StrategyType[])
const symbols = computed(() =>
  (assets.data.value ?? []).filter((asset) => asset.status === 'ACTIVE').map((a) => a.symbol),
)

const type = ref<StrategyType | ''>('')
const symbol = ref('')
const values = ref<Record<string, string>>({})
const touched = ref(false)
const serverErrors = ref<Record<string, FieldError>>({})

const fields = computed<ParamField[]>(() => (type.value ? (props.fields[type.value] ?? []) : []))
const clientErrors = computed(() => validate(fields.value, values.value))
const errors = computed<Record<string, FieldError>>(() =>
  touched.value ? { ...serverErrors.value, ...clientErrors.value } : serverErrors.value,
)
/** An error that is not about one field (e.g. the pair cannot be traded). */
const otherError = computed(() =>
  create.isError.value && paramErrors(create.error.value, fields.value) === null
    ? create.error.value
    : null,
)

function reset() {
  type.value = types.value[0] ?? ''
  symbol.value = symbols.value[0] ?? ''
  values.value = initialValues(fields.value)
  touched.value = false
  serverErrors.value = {}
  create.reset()
}

watch(open, (isOpen) => isOpen && reset(), { immediate: true })
watch(type, () => {
  values.value = initialValues(fields.value)
  touched.value = false
  serverErrors.value = {}
})
watch(types, (list) => {
  if (!type.value) type.value = list[0] ?? ''
})
watch(symbols, (list) => {
  if (!symbol.value) symbol.value = list[0] ?? ''
})

function change(name: string, value: string | number) {
  values.value = { ...values.value, [name]: String(value) }
  // The server's verdict on a field is stale once it changes.
  serverErrors.value = Object.fromEntries(
    Object.entries(serverErrors.value).filter(([field]) => field !== name),
  )
}

async function submit() {
  touched.value = true
  if (!type.value || !symbol.value || Object.keys(clientErrors.value).length > 0) return
  try {
    const created = await create.mutateAsync({
      type: type.value,
      symbol: symbol.value,
      params: paramsOf(fields.value, values.value),
    })
    open.value = false
    emit('created', created)
  } catch (error) {
    serverErrors.value = paramErrors(error, fields.value) ?? {}
  }
}
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent class="sm:max-w-lg">
      <DialogHeader>
        <DialogTitle>{{ $t('strategies.form.title') }}</DialogTitle>
        <DialogDescription>{{ $t('strategies.form.description') }}</DialogDescription>
      </DialogHeader>
      <form
        id="create-strategy"
        class="space-y-4"
        novalidate
        data-testid="create-strategy-form"
        @submit.prevent="submit"
      >
        <div class="grid gap-4 sm:grid-cols-2">
          <div class="space-y-2">
            <Label for="strategy-type">{{ $t('strategies.form.type') }}</Label>
            <select
              id="strategy-type"
              v-model="type"
              class="h-9 w-full rounded-md border bg-background px-3 text-sm"
            >
              <option v-for="item in types" :key="item" :value="item">
                {{ $t(`strategies.types.${item}`) }}
              </option>
            </select>
          </div>
          <div class="space-y-2">
            <Label for="strategy-symbol">{{ $t('strategies.form.symbol') }}</Label>
            <select
              id="strategy-symbol"
              v-model="symbol"
              class="h-9 w-full rounded-md border bg-background px-3 text-sm"
            >
              <option v-for="item in symbols" :key="item" :value="item">{{ item }}</option>
            </select>
          </div>
        </div>
        <p v-if="type" class="text-sm text-muted-foreground" data-testid="type-description">
          {{ $t(`strategies.typeDescriptions.${type}`) }}
        </p>
        <div class="grid gap-4 sm:grid-cols-2">
          <div v-for="field in fields" :key="field.name" class="space-y-2">
            <Label :for="`param-${field.name}`">{{ text.label(field.name, symbol) }}</Label>
            <select
              v-if="field.kind === 'choice'"
              :id="`param-${field.name}`"
              :value="values[field.name]"
              class="h-9 w-full rounded-md border bg-background px-3 text-sm"
              :aria-invalid="errors[field.name] !== undefined"
              @change="change(field.name, ($event.target as HTMLSelectElement).value)"
            >
              <option v-for="option in field.options" :key="option" :value="option">
                {{ text.value(field, option) }}
              </option>
            </select>
            <Input
              v-else
              :id="`param-${field.name}`"
              :model-value="values[field.name]"
              :inputmode="field.kind === 'integer' ? 'numeric' : 'decimal'"
              autocomplete="off"
              :aria-invalid="errors[field.name] !== undefined"
              @update:model-value="(value) => change(field.name, value)"
            />
            <p
              v-if="errors[field.name]"
              class="text-sm text-destructive"
              :data-testid="`error-${field.name}`"
            >
              {{ text.error(errors[field.name]!) }}
            </p>
          </div>
        </div>
        <ErrorAlert v-if="otherError" :error="otherError" />
      </form>
      <DialogFooter>
        <Button type="button" variant="outline" @click="open = false">{{
          $t('common.cancel')
        }}</Button>
        <Button
          type="submit"
          form="create-strategy"
          :disabled="create.isPending.value"
          data-testid="create-submit"
          >{{ $t('strategies.form.submit') }}</Button
        >
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
