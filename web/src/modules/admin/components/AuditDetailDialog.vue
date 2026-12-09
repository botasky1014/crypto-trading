<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import AuditResultBadge from '@/shared/components/AuditResultBadge.vue'
import DiffView from '@/shared/components/DiffView.vue'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from '@/shared/components/ui/dialog'
import { useAuditAction } from '@/shared/composables/useAuditAction'
import { formatDateTime } from '@/shared/utils/format'
import { lineDiff, prettyJson } from '@/shared/utils/lineDiff'

import type { AuditLog } from '../api/audit'

/**
 * One audit record (P6-T09): who, what, when, from where, and the resource before and after as a
 * line diff of the (masked) snapshots, keys sorted.
 */
const props = defineProps<{ log: AuditLog | null }>()
const emit = defineEmits<{ close: [] }>()

const { locale } = useI18n()
const action = useAuditAction()

const diff = computed(() =>
  props.log ? lineDiff(prettyJson(props.log.before), prettyJson(props.log.after)) : [],
)
const fields = computed(() => {
  const log = props.log
  if (!log) return []
  return [
    ['service', log.service],
    ['actor', `${log.actorId} (${log.actorType})`],
    ['onBehalfOf', log.onBehalfOf],
    ['resource', `${log.resourceType} ${log.resourceId}`],
    ['reason', log.reason],
    ['errorCode', log.errorCode],
    ['clientIp', log.clientIp],
    ['userAgent', log.userAgent],
    ['traceId', log.traceId],
    ['chain', `${log.partition} / ${log.seq}`],
  ].filter((field): field is [string, string] => field[1] != null && field[1] !== '')
})
</script>

<template>
  <Dialog :open="log !== null" @update:open="(open) => !open && emit('close')">
    <DialogContent v-if="log" class="max-h-[90vh] overflow-y-auto sm:max-w-3xl">
      <DialogHeader>
        <DialogTitle class="flex items-center gap-2"
          >{{ action(log.action) }} <AuditResultBadge :result="log.result"
        /></DialogTitle>
        <DialogDescription>{{ formatDateTime(log.occurredAt, locale) }}</DialogDescription>
      </DialogHeader>
      <dl class="grid gap-x-4 gap-y-2 text-sm sm:grid-cols-[max-content_1fr]">
        <template v-for="[name, value] in fields" :key="name">
          <dt class="text-muted-foreground">{{ $t(`audit.detail.${name}`) }}</dt>
          <dd class="font-mono text-xs break-all" :data-field="name">{{ value }}</dd>
        </template>
      </dl>
      <DiffView :lines="diff" :label="$t('audit.detail.changes')" />
    </DialogContent>
  </Dialog>
</template>
