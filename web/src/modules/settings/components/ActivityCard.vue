<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

import AuditResultBadge from '@/shared/components/AuditResultBadge.vue'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Skeleton } from '@/shared/components/ui/skeleton'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/components/ui/table'
import { useAuditAction } from '@/shared/composables/useAuditAction'
import { formatDateTime } from '@/shared/utils/format'

import { ACTIVITY_PAGE_SIZE, useActivity } from '../api/reset'

/**
 * "My activity" (design.md 12.1, P6-T09): audit records the user made or that were made for them
 * (`actorId` or `onBehalfOf` is the user), newest first, paged.
 */
const { locale } = useI18n()
const action = useAuditAction()
const page = ref(1)
const activity = useActivity(page)
const pages = computed(() =>
  Math.max(1, Math.ceil((activity.data.value?.total ?? 0) / ACTIVITY_PAGE_SIZE)),
)
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle>{{ $t('settings.activity.title') }}</CardTitle>
      <CardDescription>{{ $t('settings.activity.description') }}</CardDescription>
    </CardHeader>
    <CardContent class="space-y-4">
      <ErrorAlert
        v-if="activity.isError.value"
        :error="activity.error.value"
        :retry="() => activity.refetch()"
      />
      <Skeleton v-else-if="activity.isPending.value" class="h-24" />
      <p
        v-else-if="!activity.data.value?.items.length"
        class="py-6 text-center text-muted-foreground"
        data-testid="activity-empty"
      >
        {{ $t('settings.activity.none') }}
      </p>
      <template v-else>
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{{ $t('audit.columns.time') }}</TableHead>
              <TableHead>{{ $t('audit.columns.action') }}</TableHead>
              <TableHead>{{ $t('audit.columns.resource') }}</TableHead>
              <TableHead>{{ $t('audit.columns.by') }}</TableHead>
              <TableHead>{{ $t('audit.columns.result') }}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="item in activity.data.value.items"
              :key="item.eventId"
              data-testid="activity-row"
            >
              <TableCell class="text-sm whitespace-nowrap text-muted-foreground">{{
                formatDateTime(item.occurredAt, locale)
              }}</TableCell>
              <TableCell class="font-medium">{{ action(item.action) }}</TableCell>
              <TableCell class="max-w-56 truncate font-mono text-xs"
                >{{ item.resourceType }} {{ item.resourceId }}</TableCell
              >
              <TableCell class="text-sm">{{
                item.onBehalfOf ? $t('settings.activity.system') : $t('settings.activity.you')
              }}</TableCell>
              <TableCell><AuditResultBadge :result="item.result" /></TableCell>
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
    </CardContent>
  </Card>
</template>
