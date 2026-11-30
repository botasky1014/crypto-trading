<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'

import { Button } from '@/shared/components/ui/button'
import { useAuthStore } from '@/shared/stores/auth'

/** Keycloak redirects here after login: exchange the code, then go where the user wanted to go. */
const auth = useAuthStore()
const router = useRouter()
const failed = ref(false)

onMounted(async () => {
  try {
    const returnTo = await auth.completeLogin()
    await router.replace(returnTo)
  } catch {
    failed.value = true
  }
})
</script>

<template>
  <section class="mx-auto flex max-w-md flex-col items-center gap-4 py-24 text-center">
    <template v-if="failed">
      <p class="text-lg font-medium">{{ $t('auth.callbackFailed') }}</p>
      <Button as-child variant="outline">
        <RouterLink to="/">{{ $t('auth.backHome') }}</RouterLink>
      </Button>
    </template>
    <p v-else class="text-muted-foreground">{{ $t('auth.signingIn') }}</p>
  </section>
</template>
