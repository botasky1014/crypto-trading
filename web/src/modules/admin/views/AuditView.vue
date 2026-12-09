<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

import AuditResultBadge from '@/shared/components/AuditResultBadge.vue'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import { Card, CardContent } from '@/shared/components/ui/card'
import { Input } from '@/shared/components/ui/input'
import { Label } from '@/shared/components/ui/label'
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

import {
  AUDIT_PAGE_SIZE,
  type AuditFilter,
  type AuditLog,
  EMPTY_AUDIT_FILTER,
  useAuditLogs,
} from '../api/audit'
import AdminNav from '../components/AdminNav.vue'
import AuditDetailDialog from '../components/AuditDetailDialog.vue'

/**
 * `/admin/audit` (admin only, design.md 12.1, P6-T09): search the audit log by actor, action,
 * resource, result and time range; a row opens the record with its before / after diff. The form
 * is applied on "Search" (each search is itself recorded as AUDIT_QUERY).
 */
const { locale } = useI18n()
const action = useAuditAction()

const form = ref<AuditFilter>({ ...EMPTY_AUDIT_FILTER })
const applied = ref<AuditFilter>({ ...EMPTY_AUDIT_FILTER })
const page = ref(1)
const logs = useAuditLogs(applied, page)
const pages = computed(() =>
  Math.max(1, Math.ceil((logs.data.value?.total ?? 0) / AUDIT_PAGE_SIZE)),
)
const selected = ref<AuditLog | null>(null)

/** `datetime-local` (local time, no zone) to an instant; empty stays empty. */
function instant(local: string): string {
  return local ? new Date(local).toISOString() : ''
}

function search() {
  const next: AuditFilter = {
    ...form.value,
    action: form.value.action.trim().toUpperCase(),
    resourceType: form.value.resourceType.trim().toUpperCase(),
    from: instant(form.value.from),
    to: instant(form.value.to),
  }
  // The same search again (same filters, first page) has the same query key: read it again
  // explicitly, so records that arrived since then show up.
  const same = page.value === 1 && JSON.stringify(next) === JSON.stringify(applied.value)
  applied.value = next
  page.value = 1
  if (same) void logs.refetch()
}

function clear() {
  form.value = { ...EMPTY_AUDIT_FILTER }
  search()
}
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ $t('pages.adminAudit') }}</h1>
    <AdminNav />

    <Card>
      <CardContent>
        <form
          class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4"
          data-testid="audit-filter"
          @submit.prevent="search"
        >
          <div class="space-y-1">
            <Label for="audit-actor">{{ $t('audit.filter.actor') }}</Label>
            <Input id="audit-actor" v-model="form.actorId" autocomplete="off" />
          </div>
          <div class="space-y-1">
            <Label for="audit-action">{{ $t('audit.filter.action') }}</Label>
            <Input
              id="audit-action"
              v-model="form.action"
              list="audit-actions"
              autocomplete="off"
              placeholder="ORDER_CREATE"
            />
            <datalist id="audit-actions">
              <option v-for="code in Object.keys($tm('audit.actions'))" :key="code" :value="code">
                {{ action(code) }}
              </option>
            </datalist>
          </div>
          <div class="space-y-1">
            <Label for="audit-resource-type">{{ $t('audit.filter.resourceType') }}</Label>
            <Input
              id="audit-resource-type"
              v-model="form.resourceType"
              autocomplete="off"
              placeholder="ORDER"
            />
          </div>
          <div class="space-y-1">
            <Label for="audit-resource-id">{{ $t('audit.filter.resourceId') }}</Label>
            <Input id="audit-resource-id" v-model="form.resourceId" autocomplete="off" />
          </div>
          <div class="space-y-1">
            <Label for="audit-result">{{ $t('audit.filter.result') }}</Label>
            <select
              id="audit-result"
              v-model="form.result"
              class="h-9 w-full rounded-full border bg-background px-3 text-sm"
            >
              <option value="">{{ $t('audit.filter.anyResult') }}</option>
              <option
                v-for="result in ['SUCCESS', 'FAILURE', 'DENIED']"
                :key="result"
                :value="result"
              >
                {{ $t(`audit.results.${result}`) }}
              </option>
            </select>
          </div>
          <div class="space-y-1">
            <Label for="audit-from">{{ $t('audit.filter.from') }}</Label>
            <Input id="audit-from" v-model="form.from" type="datetime-local" />
          </div>
          <div class="space-y-1">
            <Label for="audit-to">{{ $t('audit.filter.to') }}</Label>
            <Input id="audit-to" v-model="form.to" type="datetime-local" />
          </div>
          <div class="flex items-end gap-2">
            <Button type="submit" data-testid="audit-search">{{
              $t('audit.filter.search')
            }}</Button>
            <Button type="button" variant="outline" @click="clear">{{
              $t('audit.filter.clear')
            }}</Button>
          </div>
        </form>
      </CardContent>
    </Card>

    <ErrorAlert v-if="logs.isError.value" :error="logs.error.value" :retry="() => logs.refetch()" />
    <Skeleton v-else-if="logs.isPending.value" class="h-48 rounded-xl" />
    <p
      v-else-if="!logs.data.value?.items.length"
      class="py-6 text-center text-muted-foreground"
      data-testid="audit-empty"
    >
      {{ $t('audit.none') }}
    </p>
    <template v-else>
      <p class="text-sm text-muted-foreground">
        {{ $t('audit.total', { total: logs.data.value.total }) }}
      </p>
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>{{ $t('audit.columns.time') }}</TableHead>
            <TableHead>{{ $t('audit.columns.action') }}</TableHead>
            <TableHead>{{ $t('audit.columns.actor') }}</TableHead>
            <TableHead>{{ $t('audit.columns.resource') }}</TableHead>
            <TableHead>{{ $t('audit.columns.service') }}</TableHead>
            <TableHead>{{ $t('audit.columns.result') }}</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          <TableRow
            v-for="log in logs.data.value.items"
            :key="log.eventId"
            class="cursor-pointer"
            tabindex="0"
            data-testid="audit-row"
            :data-action="log.action"
            @click="selected = log"
            @keydown.enter="selected = log"
          >
            <TableCell class="text-sm whitespace-nowrap text-muted-foreground">{{
              formatDateTime(log.occurredAt, locale)
            }}</TableCell>
            <TableCell class="font-medium">{{ action(log.action) }}</TableCell>
            <TableCell class="max-w-48 truncate font-mono text-xs">
              {{ log.actorId }}
              <span v-if="log.onBehalfOf" class="block text-muted-foreground">{{
                $t('audit.onBehalfOf', { user: log.onBehalfOf })
              }}</span>
            </TableCell>
            <TableCell class="max-w-56 truncate font-mono text-xs"
              >{{ log.resourceType }} {{ log.resourceId }}</TableCell
            >
            <TableCell class="text-sm">{{ log.service }}</TableCell>
            <TableCell><AuditResultBadge :result="log.result" /></TableCell>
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

    <AuditDetailDialog :log="selected" @close="selected = null" />
  </section>
</template>
