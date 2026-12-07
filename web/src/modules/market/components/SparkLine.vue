<script setup lang="ts">
import { computed } from 'vue'

import { cn } from '@/shared/utils/cn'
import type { Direction } from '@/shared/utils/decimal'

/**
 * A small trend line. Values are only drawn, never computed with, so plain numbers are fine here.
 * Colored by the 24-hour direction (rising / falling colors follow the user's preference).
 */
const props = defineProps<{ values: number[]; direction: Direction; label: string }>()

const WIDTH = 120
const HEIGHT = 36

const points = computed(() => {
  const values = props.values
  if (values.length < 2) return ''
  const min = Math.min(...values)
  const max = Math.max(...values)
  const span = max - min || 1
  return values
    .map((value, index) => {
      const x = (index / (values.length - 1)) * WIDTH
      const y = HEIGHT - 2 - ((value - min) / span) * (HEIGHT - 4)
      return `${x.toFixed(1)},${y.toFixed(1)}`
    })
    .join(' ')
})
</script>

<template>
  <svg
    :viewBox="`0 0 ${WIDTH} ${HEIGHT}`"
    :width="WIDTH"
    :height="HEIGHT"
    role="img"
    :aria-label="label"
    :class="
      cn(
        'overflow-visible',
        direction === 'up' && 'text-up',
        direction === 'down' && 'text-down',
        direction === 'flat' && 'text-muted-foreground',
      )
    "
    data-testid="sparkline"
  >
    <polyline
      v-if="points"
      :points="points"
      fill="none"
      stroke="currentColor"
      stroke-width="1.5"
      stroke-linejoin="round"
      stroke-linecap="round"
    />
  </svg>
</template>
