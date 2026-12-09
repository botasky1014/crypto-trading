<script setup lang="ts">
import { Badge } from '@/shared/components/ui/badge'

/** The result of an audit record: SUCCESS, FAILURE or DENIED. */
defineProps<{ result: string }>()

const variant: Record<string, 'secondary' | 'destructive' | 'outline'> = {
  SUCCESS: 'secondary',
  FAILURE: 'destructive',
  DENIED: 'destructive',
}
</script>

<template>
  <Badge :variant="variant[result] ?? 'outline'">{{
    $te(`audit.results.${result}`) ? $t(`audit.results.${result}`) : result
  }}</Badge>
</template>
