<script setup lang="ts">
import { Construction } from '@lucide/vue'
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import { Badge } from '@/shared/components/ui/badge'
import { Card, CardContent } from '@/shared/components/ui/card'

/** Placeholder for a page that is not built yet. */
const props = defineProps<{
  /** Locale key of the page name, e.g. `pages.orders`. */
  pageKey: string
}>()

const { t } = useI18n()
const page = computed(() => t(props.pageKey))
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ page }}</h1>
    <Card>
      <CardContent class="flex flex-col items-center gap-4 py-16 text-center">
        <span
          class="flex size-14 items-center justify-center rounded-full bg-accent text-accent-foreground"
        >
          <Construction class="size-7" aria-hidden="true" />
        </span>
        <Badge variant="secondary">{{ $t('comingSoon.badge') }}</Badge>
        <p class="max-w-md text-muted-foreground">{{ $t('comingSoon.description', { page }) }}</p>
      </CardContent>
    </Card>
  </section>
</template>
