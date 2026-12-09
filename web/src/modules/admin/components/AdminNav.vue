<script setup lang="ts">
import { useRoute } from 'vue-router'

import { cn } from '@/shared/utils/cn'

/** Tabs between the administration pages (design.md 12.1); the header links to the first one. */
const route = useRoute()

const tabs = [
  { name: 'admin-platform', to: '/admin/platform', labelKey: 'pages.adminPlatform' },
  { name: 'admin-audit', to: '/admin/audit', labelKey: 'pages.adminAudit' },
  { name: 'admin-configs', to: '/admin/configs', labelKey: 'pages.adminConfigs' },
] as const
</script>

<template>
  <nav :aria-label="$t('admin.nav')" class="flex gap-1 border-b">
    <RouterLink
      v-for="tab in tabs"
      :key="tab.name"
      :to="tab.to"
      :aria-current="route.name === tab.name ? 'page' : undefined"
      :class="
        cn(
          '-mb-px border-b-2 px-3 py-2 text-sm font-medium transition-colors',
          route.name === tab.name
            ? 'border-primary text-foreground'
            : 'border-transparent text-muted-foreground hover:text-foreground',
        )
      "
      >{{ $t(tab.labelKey) }}</RouterLink
    >
  </nav>
</template>
