<script setup lang="ts">
import { Badge } from '@/shared/components/ui/badge'

import type { OrderStatus } from '../api/orders'

/** An order status in the UI language, colored by outcome. */
defineProps<{ status: OrderStatus }>()

const variants: Record<OrderStatus, 'default' | 'secondary' | 'destructive' | 'outline'> = {
  NEW: 'outline',
  FUNDS_FROZEN: 'outline',
  SUBMITTING: 'outline',
  UNKNOWN: 'outline',
  ACCEPTED: 'secondary',
  PARTIALLY_FILLED: 'secondary',
  CANCEL_REQUESTED: 'outline',
  FILLED: 'default',
  CANCELED: 'outline',
  EXPIRED: 'outline',
  REJECTED: 'destructive',
  REJECTED_LOCAL: 'destructive',
}
</script>

<template>
  <Badge :variant="variants[status]" :data-status="status">{{
    $t(`orders.status.${status}`)
  }}</Badge>
</template>
