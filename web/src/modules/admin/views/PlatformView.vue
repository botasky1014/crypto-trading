<script setup lang="ts">
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Skeleton } from '@/shared/components/ui/skeleton'

import { usePlatformQuery } from '../api/admin'
import AdminNav from '../components/AdminNav.vue'
import AllocateFundsForm from '../components/AllocateFundsForm.vue'
import PlatformAssetsTable from '../components/PlatformAssetsTable.vue'
import PlatformSummary from '../components/PlatformSummary.vue'
import ReconcileDiffs from '../components/ReconcileDiffs.vue'

/**
 * `/admin/platform` (admin only, P4-T09): PLATFORM's funds, what the users hold, openings left,
 * the reconciliation differences and the top-up of a user (design.md 12.1).
 */
const platform = usePlatformQuery()
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ $t('pages.adminPlatform') }}</h1>
    <AdminNav />

    <ErrorAlert
      v-if="platform.isError.value"
      :error="platform.error.value"
      :retry="() => platform.refetch()"
    />
    <div v-else-if="platform.isPending.value" class="space-y-6" :aria-label="$t('common.loading')">
      <Skeleton class="h-36 rounded-xl" />
      <Skeleton class="h-48 rounded-xl" />
    </div>
    <template v-else-if="platform.data.value">
      <PlatformSummary :overview="platform.data.value" />
      <Card>
        <CardHeader>
          <CardTitle>{{ $t('admin.assets.title') }}</CardTitle>
          <CardDescription>{{ $t('admin.assets.description') }}</CardDescription>
        </CardHeader>
        <CardContent>
          <PlatformAssetsTable :assets="platform.data.value.assets" />
        </CardContent>
      </Card>
    </template>

    <Card>
      <CardHeader>
        <CardTitle>{{ $t('admin.diffs.title') }}</CardTitle>
        <CardDescription>{{ $t('admin.diffs.description') }}</CardDescription>
      </CardHeader>
      <CardContent>
        <ReconcileDiffs />
      </CardContent>
    </Card>

    <Card>
      <CardHeader>
        <CardTitle>{{ $t('admin.funds.title') }}</CardTitle>
        <CardDescription>{{ $t('admin.funds.description') }}</CardDescription>
      </CardHeader>
      <CardContent>
        <AllocateFundsForm />
      </CardContent>
    </Card>
  </section>
</template>
