<script setup lang="ts">
import { RefreshCw } from '@lucide/vue'
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Badge } from '@/shared/components/ui/badge'
import { Button } from '@/shared/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { USD_DIGITS } from '@/shared/composables/useAssetDigits'
import { formatDecimal } from '@/shared/utils/decimal'
import { formatDateTime } from '@/shared/utils/format'

import { type PlatformOverview, useRunReconcile } from '../api/admin'

/** Opening amount, openings left and the reconciliation state, with "run now". */
const props = defineProps<{ overview: PlatformOverview }>()

const { locale, t, te } = useI18n()
/** The opening amount is in USD (design.md 5.1.1). */
const currency = 'USD'
const run = useRunReconcile()

const lastResult = computed(() => {
  const result = props.overview.reconcile.lastResult
  if (!result) return t('admin.reconcile.never')
  const key = `admin.reconcile.result.${result}`
  return te(key) ? t(key) : result
})
</script>

<template>
  <div class="grid gap-4 md:grid-cols-3">
    <Card>
      <CardHeader>
        <CardDescription>{{ $t('admin.summary.provisionAmount') }}</CardDescription>
        <CardTitle class="text-2xl tabular-nums" data-testid="provision-amount">
          {{ formatDecimal(overview.provisionAmount, USD_DIGITS, locale) }}
          <span class="text-base font-normal text-muted-foreground">{{ currency }}</span>
        </CardTitle>
      </CardHeader>
    </Card>
    <Card>
      <CardHeader>
        <CardDescription>{{ $t('admin.summary.openingsLeft') }}</CardDescription>
        <CardTitle class="text-2xl tabular-nums" data-testid="openings-left">{{
          overview.openingsLeft.toLocaleString(locale)
        }}</CardTitle>
      </CardHeader>
    </Card>
    <Card>
      <CardHeader>
        <CardDescription>{{ $t('admin.reconcile.title') }}</CardDescription>
        <CardTitle class="flex items-center gap-2 text-2xl">
          <span data-testid="last-result">{{ lastResult }}</span>
          <Badge
            v-if="overview.reconcile.openDiffs > 0"
            variant="destructive"
            data-testid="open-diffs"
            >{{ $t('admin.reconcile.openDiffs', { count: overview.reconcile.openDiffs }) }}</Badge
          >
        </CardTitle>
      </CardHeader>
      <CardContent class="space-y-3">
        <p class="text-sm text-muted-foreground">
          {{
            overview.reconcile.lastRunAt
              ? $t('admin.reconcile.lastRunAt', {
                  time: formatDateTime(overview.reconcile.lastRunAt, locale),
                })
              : $t('admin.reconcile.noRun')
          }}
        </p>
        <Button
          size="sm"
          variant="outline"
          :disabled="run.isPending.value"
          data-testid="run-reconcile"
          @click="run.mutate()"
        >
          <RefreshCw :class="run.isPending.value && 'animate-spin'" aria-hidden="true" />
          {{ $t('admin.reconcile.runNow') }}
        </Button>
        <ErrorAlert v-if="run.isError.value" :error="run.error.value" />
      </CardContent>
    </Card>
  </div>
</template>
