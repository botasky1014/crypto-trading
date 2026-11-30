<script setup lang="ts">
import { Button } from '@/shared/components/ui/button'

const status = 404
</script>

<template>
  <section class="mx-auto flex max-w-md flex-col items-center gap-4 py-24 text-center">
    <p class="text-6xl font-semibold text-muted-foreground tabular-nums">{{ status }}</p>
    <h1 class="text-2xl font-semibold">{{ $t('pages.notFound') }}</h1>
    <p class="text-muted-foreground">{{ $t('notFound.description') }}</p>
    <Button as-child>
      <RouterLink to="/">{{ $t('notFound.backHome') }}</RouterLink>
    </Button>
  </section>
</template>
