<script setup lang="ts">
import { useMeQuery } from '@/shared/api/me'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Skeleton } from '@/shared/components/ui/skeleton'

import ActivityCard from '../components/ActivityCard.vue'
import PreferencesCard from '../components/PreferencesCard.vue'
import ProfileCard from '../components/ProfileCard.vue'
import ResetCard from '../components/ResetCard.vue'

const me = useMeQuery()
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ $t('pages.settings') }}</h1>
    <ErrorAlert v-if="me.isError.value" :error="me.error.value" :retry="() => me.refetch()" />
    <div v-else-if="me.isPending.value" class="space-y-6" :aria-label="$t('common.loading')">
      <Skeleton class="h-48 rounded-xl" />
      <Skeleton class="h-72 rounded-xl" />
    </div>
    <template v-else-if="me.data.value">
      <ProfileCard :me="me.data.value" />
      <PreferencesCard />
      <ResetCard :me="me.data.value" />
      <ActivityCard />
    </template>
  </section>
</template>
