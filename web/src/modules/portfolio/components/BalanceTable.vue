<script setup lang="ts">
import { useI18n } from 'vue-i18n'

import { useAssetDigits } from '@/shared/composables/useAssetDigits'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/components/ui/table'
import { formatDecimal } from '@/shared/utils/decimal'

import type { Balance } from '../api/portfolio'

/** The user's balances per asset: available and frozen (design.md 5.4). */
defineProps<{ balances: Balance[] }>()

const { locale } = useI18n()
const digits = useAssetDigits()
</script>

<template>
  <Table>
    <TableHeader>
      <TableRow>
        <TableHead>{{ $t('portfolio.balances.asset') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.balances.available') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.balances.frozen') }}</TableHead>
      </TableRow>
    </TableHeader>
    <TableBody>
      <TableRow v-for="balance in balances" :key="balance.asset" :data-asset="balance.asset">
        <TableCell class="font-medium">{{ balance.asset }}</TableCell>
        <TableCell class="text-right tabular-nums" data-testid="available">{{
          formatDecimal(balance.available, digits(balance.asset), locale)
        }}</TableCell>
        <TableCell class="text-right tabular-nums text-muted-foreground" data-testid="frozen">{{
          formatDecimal(balance.frozen, digits(balance.asset), locale)
        }}</TableCell>
      </TableRow>
    </TableBody>
  </Table>
</template>
