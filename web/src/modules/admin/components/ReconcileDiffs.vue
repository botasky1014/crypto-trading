<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Badge } from '@/shared/components/ui/badge'
import { Button } from '@/shared/components/ui/button'
import { Skeleton } from '@/shared/components/ui/skeleton'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/components/ui/table'
import { useAssetDigits } from '@/shared/composables/useAssetDigits'
import { formatDecimal } from '@/shared/utils/decimal'
import { formatDateTime } from '@/shared/utils/format'

import {
  DIFFS_PAGE_SIZE,
  type ReconcileDiff,
  type ReconcileDiffStatus,
  useReconcileDiffsQuery,
} from '../api/admin'
import ConfirmDiffDialog from './ConfirmDiffDialog.vue'

/** Reconciliation differences (open ones first), paged; open ones can be confirmed. */
const { locale } = useI18n()
const digits = useAssetDigits()

const filters = ['OPEN', null] as const
const status = ref<ReconcileDiffStatus | null>('OPEN')
const page = ref(1)
watch(status, () => (page.value = 1))

const diffs = useReconcileDiffsQuery(status, page)
const pages = computed(() =>
  Math.max(1, Math.ceil((diffs.data.value?.total ?? 0) / DIFFS_PAGE_SIZE)),
)
const confirming = ref<ReconcileDiff | null>(null)

const badge = {
  OPEN: 'destructive',
  CONFIRMED: 'secondary',
  RESOLVED: 'outline',
} as const
</script>

<template>
  <div class="space-y-4">
    <div class="flex gap-2" role="group" :aria-label="$t('admin.diffs.filter')">
      <Button
        v-for="filter in filters"
        :key="filter ?? 'ALL'"
        size="sm"
        :variant="status === filter ? 'default' : 'outline'"
        :aria-pressed="status === filter"
        @click="status = filter"
        >{{ $t(filter ? 'admin.diffs.openOnly' : 'admin.diffs.all') }}</Button
      >
    </div>

    <ErrorAlert
      v-if="diffs.isError.value"
      :error="diffs.error.value"
      :retry="() => diffs.refetch()"
    />
    <Skeleton v-else-if="diffs.isPending.value" class="h-24" />
    <p
      v-else-if="!diffs.data.value?.items.length"
      class="py-6 text-center text-muted-foreground"
      data-testid="diffs-empty"
    >
      {{ $t(status === 'OPEN' ? 'admin.diffs.noneOpen' : 'admin.diffs.none') }}
    </p>
    <template v-else>
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>{{ $t('admin.diffs.asset') }}</TableHead>
            <TableHead class="text-right">{{ $t('admin.diffs.local') }}</TableHead>
            <TableHead class="text-right">{{ $t('admin.diffs.remote') }}</TableHead>
            <TableHead class="text-right">{{ $t('admin.diffs.diff') }}</TableHead>
            <TableHead>{{ $t('admin.diffs.status') }}</TableHead>
            <TableHead>{{ $t('admin.diffs.lastSeen') }}</TableHead>
            <TableHead
              ><span class="sr-only">{{ $t('admin.diffs.actions') }}</span></TableHead
            >
          </TableRow>
        </TableHeader>
        <TableBody>
          <TableRow v-for="diff in diffs.data.value.items" :key="diff.id" :data-diff-id="diff.id">
            <TableCell class="font-medium">{{ diff.asset }}</TableCell>
            <TableCell class="text-right tabular-nums">{{
              formatDecimal(diff.localTotal, digits(diff.asset), locale)
            }}</TableCell>
            <TableCell class="text-right tabular-nums">{{
              formatDecimal(diff.remoteTotal, digits(diff.asset), locale)
            }}</TableCell>
            <TableCell class="text-right tabular-nums">{{
              formatDecimal(diff.diff, digits(diff.asset), locale)
            }}</TableCell>
            <TableCell>
              <Badge :variant="badge[diff.status]">{{
                $t(`admin.diffs.statuses.${diff.status}`)
              }}</Badge>
              <p v-if="diff.reason" class="mt-1 max-w-48 truncate text-xs text-muted-foreground">
                {{ diff.reason }}
              </p>
            </TableCell>
            <TableCell class="text-sm text-muted-foreground">{{
              formatDateTime(diff.lastSeenAt, locale)
            }}</TableCell>
            <TableCell class="text-right">
              <Button
                v-if="diff.status === 'OPEN'"
                size="sm"
                variant="outline"
                data-testid="confirm-diff"
                @click="confirming = diff"
                >{{ $t('admin.diffs.confirm') }}</Button
              >
            </TableCell>
          </TableRow>
        </TableBody>
      </Table>
      <div v-if="pages > 1" class="flex items-center justify-end gap-2 text-sm">
        <Button size="sm" variant="outline" :disabled="page <= 1" @click="page -= 1">{{
          $t('common.previous')
        }}</Button>
        <span class="tabular-nums text-muted-foreground">{{
          $t('common.pageOf', { page, pages })
        }}</span>
        <Button size="sm" variant="outline" :disabled="page >= pages" @click="page += 1">{{
          $t('common.next')
        }}</Button>
      </div>
    </template>

    <ConfirmDiffDialog :diff="confirming" @close="confirming = null" />
  </div>
</template>
