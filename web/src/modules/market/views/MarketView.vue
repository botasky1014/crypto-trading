<script setup lang="ts">
import { ArrowRight } from '@lucide/vue'

import ComingSoon from '@/shared/components/ComingSoon.vue'
import { Button } from '@/shared/components/ui/button'
import { useAuthStore } from '@/shared/stores/auth'

/** Home page. The market list (design.md 12.1) replaces the placeholder in P3. */
const auth = useAuthStore()
</script>

<template>
  <div class="space-y-10">
    <section class="rounded-xl bg-accent px-6 py-12 sm:px-10">
      <h1 class="max-w-2xl text-3xl font-semibold tracking-tight sm:text-4xl">
        {{ $t('home.title') }}
      </h1>
      <p class="mt-3 max-w-xl text-muted-foreground">{{ $t('home.subtitle') }}</p>
      <div class="mt-6">
        <Button v-if="auth.isAuthenticated" as-child size="lg">
          <RouterLink to="/settings">
            {{ $t('home.openSettings') }}
            <ArrowRight aria-hidden="true" />
          </RouterLink>
        </Button>
        <Button v-else size="lg" @click="auth.login('/')">
          {{ $t('home.getStarted') }}
          <ArrowRight aria-hidden="true" />
        </Button>
      </div>
    </section>
    <ComingSoon page-key="pages.market" />
  </div>
</template>
