<script setup lang="ts">
import { computed } from 'vue'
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
import { compareAssets } from '@/shared/utils/assets'
import { formatDecimal } from '@/shared/utils/decimal'

import type { PlatformAsset } from '../api/admin'

/** Per asset: PLATFORM's available and frozen funds, what the users hold and how many hold it. */
const props = defineProps<{ assets: PlatformAsset[] }>()
const sorted = computed(() => [...props.assets].sort((a, b) => compareAssets(a.asset, b.asset)))

const { locale } = useI18n()
const digits = useAssetDigits()
</script>

<template>
  <Table>
    <TableHeader>
      <TableRow>
        <TableHead>{{ $t('admin.assets.asset') }}</TableHead>
        <TableHead class="text-right">{{ $t('admin.assets.platformAvailable') }}</TableHead>
        <TableHead class="text-right">{{ $t('admin.assets.platformFrozen') }}</TableHead>
        <TableHead class="text-right">{{ $t('admin.assets.allocated') }}</TableHead>
        <TableHead class="text-right">{{ $t('admin.assets.users') }}</TableHead>
      </TableRow>
    </TableHeader>
    <TableBody>
      <TableRow v-for="asset in sorted" :key="asset.asset" :data-asset="asset.asset">
        <TableCell class="font-medium">{{ asset.asset }}</TableCell>
        <TableCell class="text-right tabular-nums" data-testid="platform-available">{{
          formatDecimal(asset.platformAvailable, digits(asset.asset), locale)
        }}</TableCell>
        <TableCell class="text-right tabular-nums">{{
          formatDecimal(asset.platformFrozen, digits(asset.asset), locale)
        }}</TableCell>
        <TableCell class="text-right tabular-nums" data-testid="allocated">{{
          formatDecimal(asset.allocated, digits(asset.asset), locale)
        }}</TableCell>
        <TableCell class="text-right tabular-nums">{{
          asset.users.toLocaleString(locale)
        }}</TableCell>
      </TableRow>
    </TableBody>
  </Table>
</template>
