<script setup lang="ts">
import { CircleAlert } from '@lucide/vue'
import { computed } from 'vue'

import { Alert, AlertDescription, AlertTitle } from '@/shared/components/ui/alert'
import { Button } from '@/shared/components/ui/button'
import { useErrorMessage } from '@/shared/composables/useErrorMessage'

/** Shows an error in the current language, with an optional retry. */
const props = defineProps<{ error: unknown; retry?: () => void }>()

const message = useErrorMessage()
const text = computed(() => message(props.error))
</script>

<template>
  <Alert variant="destructive" role="alert">
    <CircleAlert aria-hidden="true" />
    <AlertTitle>{{ $t('errors.title') }}</AlertTitle>
    <AlertDescription class="flex flex-wrap items-center gap-3">
      <span>{{ text }}</span>
      <Button v-if="retry" size="sm" variant="outline" @click="retry()">
        {{ $t('common.retry') }}
      </Button>
    </AlertDescription>
  </Alert>
</template>
