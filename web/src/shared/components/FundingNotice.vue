<script setup lang="ts">
import { TriangleAlert } from '@lucide/vue'

import type { FundingStatus } from '@/shared/api/me'
import { Alert, AlertDescription, AlertTitle } from '@/shared/components/ui/alert'

/**
 * Account opening could not fund the user (design.md 5.1.1): the platform is short of USD, an administrator tops
 * the account up. Nothing is shown for the other states.
 */
defineProps<{ status: FundingStatus | undefined }>()
</script>

<template>
  <Alert
    v-if="status === 'INSUFFICIENT_PLATFORM_FUNDS'"
    variant="destructive"
    role="status"
    class="mb-6"
  >
    <TriangleAlert aria-hidden="true" />
    <AlertTitle>{{ $t('funding.insufficientTitle') }}</AlertTitle>
    <AlertDescription>{{ $t('funding.insufficient') }}</AlertDescription>
  </Alert>
</template>
