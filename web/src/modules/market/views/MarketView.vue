<script setup lang="ts">
import { ArrowRight } from '@lucide/vue'

import { Button } from '@/shared/components/ui/button'
import { useAuthStore } from '@/shared/stores/auth'

import MarketTable from '../components/MarketTable.vue'

/**
 * Home page (design.md 12.1): the live market list. Market data needs a token (design.md 8.2), so
 * signed-out visitors see the welcome banner and a sign-in prompt instead, and no connection is
 * opened.
 */
const auth = useAuthStore()
</script>

<template>
  <MarketTable v-if="auth.isAuthenticated" />
  <section v-else class="rounded-xl bg-accent px-6 py-12 sm:px-10">
    <h1 class="max-w-2xl text-3xl font-semibold tracking-tight sm:text-4xl">
      {{ $t('home.title') }}
    </h1>
    <p class="mt-3 max-w-xl text-muted-foreground">{{ $t('home.subtitle') }}</p>
    <p class="mt-3 max-w-xl text-muted-foreground" data-testid="sign-in-prompt">
      {{ $t('market.signInPrompt') }}
    </p>
    <div class="mt-6">
      <Button size="lg" @click="auth.login('/')">
        {{ $t('home.getStarted') }}
        <ArrowRight aria-hidden="true" />
      </Button>
    </div>
  </section>
</template>
