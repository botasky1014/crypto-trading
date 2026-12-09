<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { useOrderUpdates } from '@/modules/orders/api/orderUpdates'
import { ApiError } from '@/shared/api/http'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/shared/components/ui/card'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/components/ui/dialog'
import { Skeleton } from '@/shared/components/ui/skeleton'
import { useErrorMessage } from '@/shared/composables/useErrorMessage'
import { type OrderData, useMarketChannel } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'

import {
  STRATEGIES_QUERY_KEY,
  type Strategy,
  type StrategyType,
  useDeleteStrategy,
  usePauseStrategy,
  useStartStrategy,
  useStrategiesQuery,
  useStrategyTypesQuery,
} from '../api/strategies'
import CreateStrategyDialog from '../components/CreateStrategyDialog.vue'
import SignalsCard from '../components/SignalsCard.vue'
import StrategyTable from '../components/StrategyTable.vue'
import { fieldsOf, type ParamField } from '../utils/paramsForm'

/**
 * Strategies (design.md 12.1, P7-T10): the user's instances with their parameters, status and
 * signal count; create (form from the type's JSON Schema), start, pause, delete; the signals of
 * an instance with links to their orders. Order changes (user:orders) refresh the list and the
 * signals, and are announced like on the trade page.
 */
const { t } = useI18n()
const toasts = useToastStore()
const errorMessage = useErrorMessage()
const queryClient = useQueryClient()

const types = useStrategyTypesQuery()
const strategies = useStrategiesQuery()
const start = useStartStrategy()
const pause = usePauseStrategy()
const remove = useDeleteStrategy()

useOrderUpdates()
const orderChanges = useMarketChannel<OrderData[]>('user:orders')
// A strategy order's status and the signal count change with the orders.
watch(orderChanges, (items) => {
  if (items?.length) void queryClient.invalidateQueries({ queryKey: STRATEGIES_QUERY_KEY })
})

const fields = computed(() => {
  const result: Partial<Record<StrategyType, ParamField[]>> = {}
  for (const info of types.data.value ?? []) result[info.type] = fieldsOf(info.paramsSchema)
  return result
})

const creating = ref(false)
const busy = ref<number | null>(null)
const selectedId = ref<number | null>(null)
const selected = computed(
  () => strategies.data.value?.find((strategy) => strategy.id === selectedId.value) ?? null,
)
const deleting = ref<Strategy | null>(null)

function failed(error: unknown) {
  const title =
    error instanceof ApiError && error.code === 'STRATEGY_LIMIT_REACHED'
      ? t('strategies.limitReached', { limit: String(error.properties.limit ?? '') })
      : errorMessage(error)
  toasts.show({ variant: 'error', title })
}

async function act(strategy: Strategy, action: () => Promise<unknown>, done: string) {
  busy.value = strategy.id
  try {
    await action()
    toasts.show({ variant: 'success', title: done })
  } catch (error) {
    failed(error)
  } finally {
    busy.value = null
  }
}

function onStart(strategy: Strategy) {
  void act(strategy, () => start.mutateAsync(strategy.id), t('strategies.toast.started'))
}

function onPause(strategy: Strategy) {
  const done = strategy.type === 'GRID' ? 'strategies.toast.pausedGrid' : 'strategies.toast.paused'
  void act(strategy, () => pause.mutateAsync(strategy.id), t(done))
}

async function confirmDelete() {
  const strategy = deleting.value
  if (!strategy) return
  deleting.value = null
  if (selectedId.value === strategy.id) selectedId.value = null
  await act(strategy, () => remove.mutateAsync(strategy.id), t('strategies.toast.deleted'))
}

function onCreated() {
  toasts.show({ variant: 'success', title: t('strategies.form.created') })
}
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-4">
      <h1 class="text-2xl font-semibold">{{ $t('pages.strategies') }}</h1>
      <Button :disabled="!types.data.value" data-testid="new-strategy" @click="creating = true">{{
        $t('strategies.create')
      }}</Button>
    </div>
    <Card>
      <CardHeader>
        <CardTitle>{{ $t('pages.strategies') }}</CardTitle>
      </CardHeader>
      <CardContent>
        <ErrorAlert
          v-if="strategies.isError.value"
          :error="strategies.error.value"
          :retry="() => strategies.refetch()"
        />
        <Skeleton v-else-if="strategies.isPending.value" class="h-24" />
        <p
          v-else-if="!strategies.data.value?.length"
          class="py-6 text-center text-muted-foreground"
          data-testid="strategies-empty"
        >
          {{ $t('strategies.empty') }}
        </p>
        <StrategyTable
          v-else
          :strategies="strategies.data.value"
          :fields="fields"
          :busy="busy"
          :selected="selectedId"
          data-testid="strategy-list"
          @start="onStart"
          @pause="onPause"
          @delete="(strategy) => (deleting = strategy)"
          @signals="(strategy) => (selectedId = selectedId === strategy.id ? null : strategy.id)"
        />
      </CardContent>
    </Card>
    <SignalsCard v-if="selected" :strategy="selected" @close="selectedId = null" />

    <CreateStrategyDialog v-model:open="creating" :fields="fields" @created="onCreated" />

    <Dialog :open="deleting !== null" @update:open="(value) => !value && (deleting = null)">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{{ $t('strategies.delete.title') }}</DialogTitle>
          <DialogDescription v-if="deleting">{{
            $t('strategies.delete.description', {
              type: $t(`strategies.types.${deleting.type}`),
              symbol: deleting.symbol,
            })
          }}</DialogDescription>
        </DialogHeader>
        <DialogFooter>
          <Button type="button" variant="outline" @click="deleting = null">{{
            $t('common.cancel')
          }}</Button>
          <Button
            type="button"
            variant="destructive"
            data-testid="delete-confirm"
            @click="confirmDelete"
            >{{ $t('strategies.delete.confirm') }}</Button
          >
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
