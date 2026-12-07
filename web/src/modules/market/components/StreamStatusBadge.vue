<script setup lang="ts">
import { computed } from 'vue'

import type { StreamStatus } from '@/shared/composables/useMarketStream'
import { cn } from '@/shared/utils/cn'

/** Whether prices are live (design.md 12.3: the stream reconnects by itself). */
const props = defineProps<{ status: StreamStatus }>()

const live = computed(() => props.status === 'open')
</script>

<template>
  <span
    class="inline-flex items-center gap-2 rounded-full bg-muted px-3 py-1 text-xs font-medium text-muted-foreground"
    role="status"
    data-testid="stream-status"
    :data-status="status"
  >
    <span
      :class="cn('size-2 rounded-full', live ? 'bg-primary' : 'animate-pulse bg-muted-foreground')"
      aria-hidden="true"
    />
    {{ $t(`market.status.${status}`) }}
  </span>
</template>
