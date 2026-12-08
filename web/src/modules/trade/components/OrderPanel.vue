<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import type { Asset } from '@/modules/market/types'
import { type Order, usePlaceOrder } from '@/modules/orders/api/orders'
import { useRejectReason } from '@/modules/orders/utils/rejectReason'
import { useBalances } from '@/modules/portfolio/api/portfolio'
import { Alert, AlertDescription } from '@/shared/components/ui/alert'
import { Button } from '@/shared/components/ui/button'
import { Input } from '@/shared/components/ui/input'
import { Label } from '@/shared/components/ui/label'
import { useAssetDigits } from '@/shared/composables/useAssetDigits'
import { useErrorMessage } from '@/shared/composables/useErrorMessage'
import { useToastStore } from '@/shared/stores/toasts'
import { cn } from '@/shared/utils/cn'
import { formatDecimal } from '@/shared/utils/decimal'

import {
  baseAsset,
  byNotional,
  checkOrder,
  type Field,
  type OrderDraft,
  quoteAsset,
  roundDownTo,
  USD_DIGITS,
} from '../utils/orderForm'

/**
 * Order panel (design.md 12.1, P5-T09): buy / sell, market / limit, GTC / IOC; a market buy by
 * quantity or by USD amount. Checks the pair's precision and limits before sending, shows the
 * available balance, the estimated amount and fee, and sends one `Idempotency-Key` per order:
 * the key changes only after an answer or when the order is edited, so a double click or a retry
 * cannot place a second order.
 */
const props = defineProps<{
  symbol: string
  asset: Asset
  bestAsk: string | null
  bestBid: string | null
  lastPrice: string | null
  priceDigits: number
}>()

const { t, locale } = useI18n()
const digits = useAssetDigits()
const errorMessage = useErrorMessage()
const rejectReason = useRejectReason()
const toasts = useToastStore()
const balances = useBalances()
const place = usePlaceOrder()

const draft = reactive<OrderDraft>({
  side: 'BUY',
  type: 'LIMIT',
  tif: 'GTC',
  mode: 'QTY',
  qty: '',
  notional: '',
  limitPrice: '',
})

const base = computed(() => baseAsset(props.symbol))
const quote = computed(() => quoteAsset(props.symbol))

function available(asset: string): string | null {
  if (!balances.data.value) return null
  return balances.data.value.find((balance) => balance.asset === asset)?.available ?? '0'
}

const referencePrice = computed(
  () => (draft.side === 'BUY' ? props.bestAsk : props.bestBid) ?? props.lastPrice,
)
const checked = computed(() =>
  checkOrder(draft, {
    asset: props.asset,
    referencePrice: referencePrice.value,
    quoteAvailable: available(quote.value),
    baseAvailable: available(base.value),
  }),
)
const notionalOrder = computed(() => byNotional(draft))

/** Errors show once a field was left or a submit was tried. */
const touched = reactive<Record<Field, boolean>>({
  qty: false,
  notional: false,
  limitPrice: false,
  form: false,
})
function error(field: Field): string | null {
  const found = checked.value.errors[field]
  if (!found || !(touched[field] || touched.form)) return null
  return t(`trade.orderForm.errors.${found.key}`, found.params ?? {})
}

/** One key per order the user means to place. */
const idempotencyKey = ref(crypto.randomUUID())
watch(
  draft,
  () => {
    if (!place.isPending.value) idempotencyKey.value = crypto.randomUUID()
  },
  { deep: true },
)

/** A limit price to start from: the last price, on the price grid. */
watch(
  () => [props.symbol, draft.type, props.lastPrice] as const,
  () => {
    if (draft.type === 'LIMIT' && draft.limitPrice === '' && props.lastPrice) {
      draft.limitPrice = roundDownTo(props.lastPrice, props.asset.priceIncrement)
    }
  },
  { immediate: true },
)
watch(
  () => props.symbol,
  () => {
    draft.qty = ''
    draft.notional = ''
    draft.limitPrice = props.lastPrice
      ? roundDownTo(props.lastPrice, props.asset.priceIncrement)
      : ''
    Object.assign(touched, { qty: false, notional: false, limitPrice: false, form: false })
    lastRejected.value = null
  },
)

function leave(field: 'qty' | 'notional' | 'limitPrice') {
  touched[field] = true
  if (field === 'qty') draft.qty = roundDownTo(draft.qty, props.asset.qtyIncrement)
  if (field === 'limitPrice')
    draft.limitPrice = roundDownTo(draft.limitPrice, props.asset.priceIncrement)
  if (field === 'notional') draft.notional = roundDownTo(draft.notional, '0.01')
}

const lastRejected = ref<Order | null>(null)
let sending = false

async function submit() {
  touched.form = true
  const body = checked.value.request
  if (!body || sending) return
  sending = true
  lastRejected.value = null
  try {
    const order = await place.mutateAsync({ body, key: idempotencyKey.value })
    if (order.status === 'REJECTED_LOCAL') {
      lastRejected.value = order
      toasts.show({
        variant: 'error',
        title: t('orders.toast.rejected', {
          id: order.orderId,
          side: t(`orders.side.${order.side}`),
          symbol: order.symbol,
        }),
        description: rejectReason(order.rejectReason),
      })
    } else {
      toasts.show({
        variant: 'success',
        title: t('orders.toast.submitted', {
          id: order.orderId,
          side: t(`orders.side.${order.side}`),
          symbol: order.symbol,
        }),
      })
      draft.qty = ''
      draft.notional = ''
      Object.assign(touched, { qty: false, notional: false, form: false })
    }
    idempotencyKey.value = crypto.randomUUID()
  } catch (failure) {
    // No answer or an error: the same key again on the next click returns the same order.
    toasts.show({
      variant: 'error',
      title: t('trade.orderForm.failed'),
      description: errorMessage(failure),
    })
  } finally {
    sending = false
  }
}

function money(value: { toFixed(digits: number): string } | null, asset: string): string {
  return value === null ? '-' : formatDecimal(value.toFixed(18), digits(asset), locale.value)
}
const availableText = computed(() => {
  const asset = draft.side === 'BUY' ? quote.value : base.value
  const amount = available(asset)
  return amount === null ? '-' : `${formatDecimal(amount, digits(asset), locale.value)} ${asset}`
})

const segment = (active: boolean) =>
  cn('flex-1 rounded-full', active ? '' : 'text-muted-foreground')
</script>

<template>
  <form class="space-y-4" novalidate data-testid="order-form" @submit.prevent="submit">
    <div class="flex gap-2" role="group" :aria-label="$t('trade.orderForm.side')">
      <Button
        type="button"
        :class="cn('flex-1', draft.side === 'BUY' && 'bg-up text-white hover:bg-up/90')"
        :variant="draft.side === 'BUY' ? 'default' : 'outline'"
        :aria-pressed="draft.side === 'BUY'"
        data-side="BUY"
        @click="draft.side = 'BUY'"
        >{{ $t('orders.side.BUY') }}</Button
      >
      <Button
        type="button"
        :class="cn('flex-1', draft.side === 'SELL' && 'bg-down text-white hover:bg-down/90')"
        :variant="draft.side === 'SELL' ? 'default' : 'outline'"
        :aria-pressed="draft.side === 'SELL'"
        data-side="SELL"
        @click="draft.side = 'SELL'"
        >{{ $t('orders.side.SELL') }}</Button
      >
    </div>

    <div class="flex gap-2" role="group" :aria-label="$t('trade.orderForm.type')">
      <Button
        v-for="type in ['LIMIT', 'MARKET'] as const"
        :key="type"
        type="button"
        size="sm"
        :class="segment(draft.type === type)"
        :variant="draft.type === type ? 'secondary' : 'ghost'"
        :aria-pressed="draft.type === type"
        :data-type="type"
        @click="draft.type = type"
        >{{ $t(`orders.type.${type}`) }}</Button
      >
    </div>

    <div
      v-if="draft.type === 'MARKET' && draft.side === 'BUY'"
      class="flex gap-2"
      role="group"
      :aria-label="$t('trade.orderForm.sizeMode')"
    >
      <Button
        v-for="mode in ['QTY', 'NOTIONAL'] as const"
        :key="mode"
        type="button"
        size="xs"
        :class="segment(draft.mode === mode)"
        :variant="draft.mode === mode ? 'secondary' : 'ghost'"
        :aria-pressed="draft.mode === mode"
        :data-mode="mode"
        @click="draft.mode = mode"
        >{{ $t(`trade.orderForm.modes.${mode}`, { asset: base }) }}</Button
      >
    </div>

    <div v-if="draft.type === 'LIMIT'" class="space-y-1.5">
      <Label for="order-price">{{ $t('trade.orderForm.limitPrice', { asset: quote }) }}</Label>
      <Input
        id="order-price"
        v-model="draft.limitPrice"
        inputmode="decimal"
        autocomplete="off"
        :aria-invalid="error('limitPrice') !== null"
        @blur="leave('limitPrice')"
      />
      <p v-if="error('limitPrice')" class="text-xs text-destructive" data-testid="error-limitPrice">
        {{ error('limitPrice') }}
      </p>
    </div>

    <div v-if="notionalOrder" class="space-y-1.5">
      <Label for="order-notional">{{ $t('trade.orderForm.notional', { asset: quote }) }}</Label>
      <Input
        id="order-notional"
        v-model="draft.notional"
        inputmode="decimal"
        autocomplete="off"
        :aria-invalid="error('notional') !== null"
        @blur="leave('notional')"
      />
      <p v-if="error('notional')" class="text-xs text-destructive" data-testid="error-notional">
        {{ error('notional') }}
      </p>
    </div>
    <div v-else class="space-y-1.5">
      <Label for="order-qty">{{ $t('trade.orderForm.qty', { asset: base }) }}</Label>
      <Input
        id="order-qty"
        v-model="draft.qty"
        inputmode="decimal"
        autocomplete="off"
        :aria-invalid="error('qty') !== null"
        @blur="leave('qty')"
      />
      <p v-if="error('qty')" class="text-xs text-destructive" data-testid="error-qty">
        {{ error('qty') }}
      </p>
    </div>

    <div class="flex gap-2" role="group" :aria-label="$t('trade.orderForm.tif')">
      <Button
        v-for="tif in ['GTC', 'IOC'] as const"
        :key="tif"
        type="button"
        size="xs"
        :class="segment(draft.tif === tif)"
        :variant="draft.tif === tif ? 'secondary' : 'ghost'"
        :aria-pressed="draft.tif === tif"
        :title="$t(`trade.orderForm.tifs.${tif}`)"
        :data-tif="tif"
        @click="draft.tif = tif"
        >{{ tif }}</Button
      >
    </div>

    <dl class="space-y-1 text-sm">
      <div class="flex justify-between gap-2">
        <dt class="text-muted-foreground">{{ $t('trade.orderForm.available') }}</dt>
        <dd data-testid="available">{{ availableText }}</dd>
      </div>
      <div v-if="notionalOrder" class="flex justify-between gap-2">
        <dt class="text-muted-foreground">{{ $t('trade.orderForm.estimatedQty') }}</dt>
        <dd data-testid="estimated-qty">
          {{ checked.estimate.qty ? `${money(checked.estimate.qty, base)} ${base}` : '-' }}
        </dd>
      </div>
      <div class="flex justify-between gap-2">
        <dt class="text-muted-foreground">{{ $t('trade.orderForm.estimatedAmount') }}</dt>
        <dd data-testid="estimated-amount">
          {{
            checked.estimate.amount
              ? `${formatDecimal(checked.estimate.amount.toFixed(18), USD_DIGITS, locale)} ${quote}`
              : '-'
          }}
        </dd>
      </div>
      <div class="flex justify-between gap-2">
        <dt class="text-muted-foreground">{{ $t('trade.orderForm.estimatedFee') }}</dt>
        <dd data-testid="estimated-fee">
          {{
            checked.estimate.fee
              ? `${money(checked.estimate.fee, checked.estimate.feeAsset)} ${checked.estimate.feeAsset}`
              : '-'
          }}
        </dd>
      </div>
    </dl>

    <p v-if="error('form')" class="text-sm text-destructive" data-testid="error-form">
      {{ error('form') }}
    </p>
    <Alert v-if="lastRejected" variant="destructive" data-testid="rejected">
      <AlertDescription>
        {{ $t('trade.orderForm.rejected', { reason: rejectReason(lastRejected.rejectReason) }) }}
      </AlertDescription>
    </Alert>

    <Button
      type="submit"
      :class="
        cn(
          'w-full text-white',
          draft.side === 'BUY' ? 'bg-up hover:bg-up/90' : 'bg-down hover:bg-down/90',
        )
      "
      :disabled="place.isPending.value"
      data-testid="submit-order"
    >
      {{
        $t(draft.side === 'BUY' ? 'trade.orderForm.submitBuy' : 'trade.orderForm.submitSell', {
          asset: base,
        })
      }}
    </Button>
    <p class="text-xs text-muted-foreground">{{ $t('trade.orderForm.feeNote') }}</p>
  </form>
</template>
