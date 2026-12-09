<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { Check, Circle, LoaderCircle } from '@lucide/vue'
import { computed, onScopeDispose, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { ME_QUERY_KEY, type Me } from '@/shared/api/me'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Skeleton } from '@/shared/components/ui/skeleton'
import { useMarketChannel } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { formatDateTime } from '@/shared/utils/format'
import { ORDERS_QUERY_KEY } from '@/modules/orders/api/orders'
import { BALANCES_QUERY_KEY } from '@/modules/portfolio/api/portfolio'

import {
  ACTIVITY_QUERY_KEY,
  RESET_QUERY_KEY,
  RESET_STEPS,
  type ResetStep,
  useResetInfo,
  useStartReset,
} from '../api/reset'
import ResetConfirmDialog from './ResetConfirmDialog.vue'

/**
 * Self-service reset (design.md 5.1.2, 12.1; P6-T09): what it does, when the next one is allowed,
 * a second confirmation, the progress while it runs (polled, and the `user:notice` RESET_DONE push
 * ends the wait early) and a notice when it is done.
 */
const props = defineProps<{ me: Me; pollInterval?: number }>()

const { locale, t } = useI18n()
const queryClient = useQueryClient()
const toasts = useToastStore()
const info = useResetInfo(props.pollInterval)
const start = useStartReset()
const confirming = ref(false)

const latest = computed(() => info.data.value?.latest ?? null)
const running = computed(() => latest.value?.status === 'RUNNING')

// The next allowed time only counts while it is in the future; re-checked every minute.
const now = ref(Date.now())
const clock = setInterval(() => (now.value = Date.now()), 60_000)
onScopeDispose(() => clearInterval(clock))
const nextAvailableAt = computed(() => {
  const next = info.data.value?.nextAvailableAt
  return next && new Date(next).getTime() > now.value ? next : null
})
const notOpened = computed(() => props.me.fundingStatus === 'PENDING')
const canReset = computed(
  () => !running.value && !nextAvailableAt.value && !notOpened.value && !start.isPending.value,
)

function stepState(step: ResetStep): 'done' | 'current' | 'pending' {
  const current = latest.value?.step
  if (!current || current === 'DONE') return 'done'
  const index = RESET_STEPS.indexOf(step)
  const currentIndex = RESET_STEPS.indexOf(current)
  return index < currentIndex ? 'done' : index === currentIndex ? 'current' : 'pending'
}

function confirm() {
  start.mutate(undefined, { onSettled: () => (confirming.value = false) })
}

// The push that the reset is done (only listened to while one runs): read the state again now.
const notice = useMarketChannel<{ type: string }>(() => (running.value ? 'user:notice' : null))
watch(notice, (message) => {
  if (message?.type === 'RESET_DONE') {
    void queryClient.invalidateQueries({ queryKey: RESET_QUERY_KEY })
  }
})

// Running -> done in this page: tell the user and read what the reset changed.
watch(
  () => latest.value?.status,
  (status, previous) => {
    if (previous !== 'RUNNING' || status !== 'DONE') return
    const short = latest.value?.fundingStatus === 'INSUFFICIENT_PLATFORM_FUNDS'
    toasts.show({
      variant: short ? 'info' : 'success',
      title: t('settings.reset.doneTitle'),
      description: t(short ? 'settings.reset.doneShort' : 'settings.reset.doneFunded'),
    })
    for (const queryKey of [
      ME_QUERY_KEY,
      BALANCES_QUERY_KEY,
      ORDERS_QUERY_KEY,
      ACTIVITY_QUERY_KEY,
    ]) {
      void queryClient.invalidateQueries({ queryKey })
    }
  },
)
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle>{{ $t('settings.reset.title') }}</CardTitle>
      <CardDescription>{{ $t('settings.reset.description') }}</CardDescription>
    </CardHeader>
    <CardContent class="space-y-4">
      <ErrorAlert
        v-if="info.isError.value"
        :error="info.error.value"
        :retry="() => info.refetch()"
      />
      <Skeleton v-else-if="info.isPending.value" class="h-10" />
      <template v-else>
        <div v-if="running" class="space-y-3" data-testid="reset-progress">
          <p class="text-sm font-medium" role="status">{{ $t('settings.reset.running') }}</p>
          <ol class="space-y-2">
            <li
              v-for="step in RESET_STEPS"
              :key="step"
              :data-step="step"
              :data-state="stepState(step)"
              :aria-current="stepState(step) === 'current' ? 'step' : undefined"
              class="flex items-center gap-2 text-sm"
              :class="stepState(step) === 'pending' && 'text-muted-foreground'"
            >
              <Check v-if="stepState(step) === 'done'" class="text-primary" aria-hidden="true" />
              <LoaderCircle
                v-else-if="stepState(step) === 'current'"
                class="animate-spin text-primary"
                aria-hidden="true"
              />
              <Circle v-else aria-hidden="true" />
              {{ $t(`settings.reset.steps.${step}`) }}
            </li>
          </ol>
        </div>
        <template v-else>
          <p
            v-if="latest?.finishedAt"
            class="text-sm text-muted-foreground"
            data-testid="reset-last"
          >
            {{ $t('settings.reset.last', { time: formatDateTime(latest.finishedAt, locale) }) }}
          </p>
          <p v-if="nextAvailableAt" class="text-sm" data-testid="reset-next">
            {{ $t('settings.reset.next', { time: formatDateTime(nextAvailableAt, locale) }) }}
          </p>
          <p v-else-if="notOpened" class="text-sm text-muted-foreground">
            {{ $t('settings.reset.notOpened') }}
          </p>
          <ErrorAlert v-if="start.isError.value" :error="start.error.value" />
          <Button
            variant="destructive"
            :disabled="!canReset"
            data-testid="reset-start"
            @click="confirming = true"
            >{{ $t('settings.reset.start') }}</Button
          >
        </template>
      </template>
      <ResetConfirmDialog
        :open="confirming"
        :pending="start.isPending.value"
        @confirm="confirm"
        @close="confirming = false"
      />
    </CardContent>
  </Card>
</template>
