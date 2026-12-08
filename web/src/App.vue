<script setup lang="ts">
import { useTitle } from '@vueuse/core'
import { computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'

import { useMeQuery } from '@/shared/api/me'
import AppHeader from '@/shared/components/AppHeader.vue'
import FundingNotice from '@/shared/components/FundingNotice.vue'
import ToastViewport from '@/shared/components/ToastViewport.vue'
import { useApplyPreferences } from '@/shared/composables/useApplyPreferences'
import { useFundingRefresh } from '@/shared/composables/useFundingRefresh'
import { useAuthStore } from '@/shared/stores/auth'
import { usePreferencesStore } from '@/shared/stores/preferences'

const auth = useAuthStore()
const preferences = usePreferencesStore()
const route = useRoute()
const { t } = useI18n()

useApplyPreferences()

// After sign-in the server's preferences win over the browser defaults (design.md 12.4).
const me = useMeQuery(() => auth.isAuthenticated)
watch(
  () => me.data.value?.preferences,
  (serverPreferences) => {
    if (serverPreferences) preferences.set(serverPreferences)
  },
  { immediate: true },
)
useFundingRefresh(() => (auth.isAuthenticated ? me.data.value?.fundingStatus : undefined))

useTitle(
  computed(() => {
    const appName = t('app.name')
    return route.meta.titleKey ? `${t(route.meta.titleKey)} · ${appName}` : appName
  }),
)
</script>

<template>
  <div class="min-h-dvh">
    <AppHeader />
    <main class="mx-auto max-w-6xl px-4 py-8">
      <FundingNotice v-if="auth.isAuthenticated" :status="me.data.value?.fundingStatus" />
      <RouterView />
    </main>
    <ToastViewport />
  </div>
</template>
