<script setup lang="ts">
import { cn } from '@/shared/utils/cn'

import { TIMEFRAMES, type Timeframe } from '../types'

/** Bar length switch of the chart. */
defineProps<{ modelValue: Timeframe }>()
const emit = defineEmits<{ 'update:modelValue': [Timeframe] }>()
</script>

<template>
  <div
    class="inline-flex rounded-full bg-muted p-1"
    role="radiogroup"
    :aria-label="$t('trade.timeframe.label')"
  >
    <button
      v-for="timeframe in TIMEFRAMES"
      :key="timeframe"
      type="button"
      role="radio"
      :aria-checked="modelValue === timeframe"
      :data-timeframe="timeframe"
      :class="
        cn(
          'rounded-full px-3 py-1 text-xs font-medium text-muted-foreground transition-colors',
          modelValue === timeframe && 'bg-background text-foreground shadow-sm',
        )
      "
      @click="emit('update:modelValue', timeframe)"
    >
      {{ $t(`trade.timeframe.${timeframe}`) }}
    </button>
  </div>
</template>
