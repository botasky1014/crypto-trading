<script setup lang="ts">
import { CircleCheck } from '@lucide/vue'
import { computed, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Alert, AlertDescription } from '@/shared/components/ui/alert'
import { Button } from '@/shared/components/ui/button'
import { Input } from '@/shared/components/ui/input'
import { Label } from '@/shared/components/ui/label'
import { Textarea } from '@/shared/components/ui/textarea'
import { USD_DIGITS } from '@/shared/composables/useAssetDigits'
import { formatDecimal } from '@/shared/utils/decimal'

import { type AllocateFundsResponse, useAllocateFunds } from '../api/admin'

/**
 * Tops up a user's USD from PLATFORM (design.md 5.1.1 step 7). The user ID is the one on the
 * user's settings page (Keycloak `sub`); amount and reason are required.
 */
const { locale } = useI18n()
const allocate = useAllocateFunds()

const form = reactive({ userId: '', amount: '', reason: '' })
const touched = ref(false)
const done = ref<AllocateFundsResponse | null>(null)

/** A positive USD amount with at most cents. */
const AMOUNT = /^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/

const errors = computed(() => ({
  userId: form.userId.trim() === '' ? 'admin.funds.userIdRequired' : null,
  amount:
    !AMOUNT.test(form.amount.trim()) || /^0(?:\.0{1,2})?$/.test(form.amount.trim())
      ? 'admin.funds.amountInvalid'
      : null,
  reason: form.reason.trim() === '' ? 'admin.reasonRequired' : null,
}))
const valid = computed(() => Object.values(errors.value).every((error) => error === null))

const usdAfter = computed(
  () => done.value?.balances.find((balance) => balance.asset === 'USD')?.available ?? null,
)

function submit() {
  touched.value = true
  done.value = null
  if (!valid.value) return
  allocate.mutate(
    { userId: form.userId.trim(), amount: form.amount.trim(), reason: form.reason.trim() },
    {
      onSuccess: (response) => {
        done.value = response
        form.amount = ''
        form.reason = ''
        touched.value = false
      },
    },
  )
}
</script>

<template>
  <form class="grid gap-4 md:grid-cols-2" novalidate @submit.prevent="submit">
    <div class="space-y-2">
      <Label for="funds-user">{{ $t('admin.funds.userId') }}</Label>
      <Input
        id="funds-user"
        v-model="form.userId"
        autocomplete="off"
        :aria-invalid="touched && errors.userId !== null"
      />
      <p v-if="touched && errors.userId" class="text-sm text-destructive">
        {{ $t(errors.userId) }}
      </p>
    </div>
    <div class="space-y-2">
      <Label for="funds-amount">{{ $t('admin.funds.amount') }}</Label>
      <Input
        id="funds-amount"
        v-model="form.amount"
        inputmode="decimal"
        autocomplete="off"
        :aria-invalid="touched && errors.amount !== null"
      />
      <p v-if="touched && errors.amount" class="text-sm text-destructive">
        {{ $t(errors.amount) }}
      </p>
    </div>
    <div class="space-y-2 md:col-span-2">
      <Label for="funds-reason">{{ $t('admin.reason') }}</Label>
      <Textarea
        id="funds-reason"
        v-model="form.reason"
        :aria-invalid="touched && errors.reason !== null"
      />
      <p v-if="touched && errors.reason" class="text-sm text-destructive">
        {{ $t(errors.reason) }}
      </p>
    </div>
    <div class="space-y-3 md:col-span-2">
      <ErrorAlert v-if="allocate.isError.value" :error="allocate.error.value" />
      <Alert v-if="done" role="status" data-testid="funds-done">
        <CircleCheck aria-hidden="true" />
        <AlertDescription>{{
          $t('admin.funds.done', {
            amount: formatDecimal(done.amount, USD_DIGITS, locale),
            userId: done.userId,
            balance: usdAfter === null ? '-' : formatDecimal(usdAfter, USD_DIGITS, locale),
          })
        }}</AlertDescription>
      </Alert>
      <Button type="submit" :disabled="allocate.isPending.value" data-testid="funds-submit">{{
        $t('admin.funds.submit')
      }}</Button>
    </div>
  </form>
</template>
