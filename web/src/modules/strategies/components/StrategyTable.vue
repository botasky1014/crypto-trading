<script setup lang="ts">
import { useI18n } from 'vue-i18n'

import { Button } from '@/shared/components/ui/button'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/components/ui/table'
import { formatDateTime } from '@/shared/utils/format'

import type { Strategy } from '../api/strategies'
import type { ParamField } from '../utils/paramsForm'
import { useParamText } from '../utils/paramText'
import StrategyStatusBadge from './StrategyStatusBadge.vue'

/**
 * The user's strategies: type, pair, parameters, status, signal count; start or pause, delete
 * (paused only), and the signals.
 */
const props = defineProps<{
  strategies: Strategy[]
  /** Fields of each type, for the parameter labels (empty until the types are loaded). */
  fields: Partial<Record<Strategy['type'], ParamField[]>>
  /** Instance with an action in progress (its buttons are disabled). */
  busy: number | null
  /** Instance whose signals are shown. */
  selected: number | null
}>()
const emit = defineEmits<{
  start: [strategy: Strategy]
  pause: [strategy: Strategy]
  delete: [strategy: Strategy]
  signals: [strategy: Strategy]
}>()

const { locale } = useI18n()
const text = useParamText()

function params(strategy: Strategy): { name: string; label: string; value: string }[] {
  const known = props.fields[strategy.type]
  const names = known?.map((field) => field.name) ?? Object.keys(strategy.params)
  return names
    .filter((name) => name in strategy.params)
    .map((name) => ({
      name,
      label: text.label(name, strategy.symbol),
      value: text.value(
        known?.find((field) => field.name === name),
        strategy.params[name],
      ),
    }))
}
</script>

<template>
  <Table>
    <TableHeader>
      <TableRow>
        <TableHead>{{ $t('strategies.columns.type') }}</TableHead>
        <TableHead>{{ $t('strategies.columns.symbol') }}</TableHead>
        <TableHead>{{ $t('strategies.columns.params') }}</TableHead>
        <TableHead>{{ $t('strategies.columns.status') }}</TableHead>
        <TableHead class="text-right">{{ $t('strategies.columns.signals') }}</TableHead>
        <TableHead>{{ $t('strategies.columns.created') }}</TableHead>
        <TableHead class="text-right">
          <span class="sr-only">{{ $t('strategies.columns.actions') }}</span>
        </TableHead>
      </TableRow>
    </TableHeader>
    <TableBody>
      <TableRow
        v-for="strategy in strategies"
        :key="strategy.id"
        :data-strategy-id="strategy.id"
        :data-state="selected === strategy.id ? 'selected' : undefined"
      >
        <TableCell class="font-medium">{{ $t(`strategies.types.${strategy.type}`) }}</TableCell>
        <TableCell>{{ strategy.symbol }}</TableCell>
        <TableCell>
          <dl class="grid grid-cols-[auto_1fr] gap-x-3 text-sm" data-testid="strategy-params">
            <template v-for="param in params(strategy)" :key="param.name">
              <dt class="text-muted-foreground">{{ param.label }}</dt>
              <dd class="tabular-nums">{{ param.value }}</dd>
            </template>
          </dl>
        </TableCell>
        <TableCell><StrategyStatusBadge :status="strategy.status" /></TableCell>
        <TableCell class="text-right tabular-nums" data-testid="signal-count">{{
          strategy.signalCount
        }}</TableCell>
        <TableCell class="whitespace-nowrap text-muted-foreground">{{
          formatDateTime(strategy.createdAt, locale)
        }}</TableCell>
        <TableCell>
          <div class="flex justify-end gap-2">
            <Button
              v-if="strategy.status === 'RUNNING'"
              size="sm"
              variant="outline"
              :disabled="busy === strategy.id"
              data-testid="pause"
              @click="emit('pause', strategy)"
              >{{ $t('strategies.actions.pause') }}</Button
            >
            <Button
              v-else
              size="sm"
              :disabled="busy === strategy.id"
              data-testid="start"
              @click="emit('start', strategy)"
              >{{ $t('strategies.actions.start') }}</Button
            >
            <Button
              size="sm"
              variant="outline"
              :aria-pressed="selected === strategy.id"
              data-testid="show-signals"
              @click="emit('signals', strategy)"
              >{{ $t('strategies.actions.signals') }}</Button
            >
            <Button
              v-if="strategy.status === 'PAUSED'"
              size="sm"
              variant="ghost"
              class="text-destructive"
              :disabled="busy === strategy.id"
              data-testid="delete"
              @click="emit('delete', strategy)"
              >{{ $t('strategies.actions.delete') }}</Button
            >
          </div>
        </TableCell>
      </TableRow>
    </TableBody>
  </Table>
</template>
