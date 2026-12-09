<script setup lang="ts">
import { cn } from '@/shared/utils/cn'

import { EQUITY_RANGES, type EquityRange } from '../api/portfolio'

/** Range switch of the equity curve: 1 day, 7 days, 30 days. */
defineProps<{ modelValue: EquityRange }>()
const emit = defineEmits<{ 'update:modelValue': [EquityRange] }>()
</script>

<template>
  <div
    class="inline-flex rounded-full bg-muted p-1"
    role="radiogroup"
    :aria-label="$t('portfolio.equity.range')"
  >
    <button
      v-for="range in EQUITY_RANGES"
      :key="range"
      type="button"
      role="radio"
      :aria-checked="modelValue === range"
      :data-range="range"
      :class="
        cn(
          'rounded-full px-3 py-1 text-xs font-medium text-muted-foreground transition-colors',
          modelValue === range && 'bg-background text-foreground shadow-sm',
        )
      "
      @click="emit('update:modelValue', range)"
    >
      {{ $t(`portfolio.equity.ranges.${range}`) }}
    </button>
  </div>
</template>
