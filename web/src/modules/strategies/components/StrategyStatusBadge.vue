<script setup lang="ts">
import { Badge } from '@/shared/components/ui/badge'

import type { StrategyStatus } from '../api/strategies'

defineProps<{ status: StrategyStatus }>()
</script>

<template>
  <Badge :variant="status === 'RUNNING' ? 'default' : 'secondary'" data-testid="strategy-status">{{
    $t(`strategies.status.${status}`)
  }}</Badge>
</template>
