<script setup lang="ts">
import { CircleCheck, CircleX, Info, X } from '@lucide/vue'

import { useToastStore } from '@/shared/stores/toasts'
import { cn } from '@/shared/utils/cn'

/** Shows the toasts of the toast store, newest at the bottom; each closes itself after a while. */
const store = useToastStore()
const icons = { success: CircleCheck, error: CircleX, info: Info } as const
</script>

<template>
  <section
    class="pointer-events-none fixed right-4 bottom-4 z-[60] flex w-80 flex-col gap-2"
    :aria-label="$t('common.notifications')"
    aria-live="polite"
  >
    <div
      v-for="toast in store.toasts"
      :key="toast.id"
      role="status"
      :data-variant="toast.variant"
      data-testid="toast"
      class="pointer-events-auto flex items-start gap-3 rounded-2xl border bg-card p-4 text-card-foreground shadow-lg"
    >
      <component
        :is="icons[toast.variant]"
        :class="
          cn(
            'mt-0.5 size-4 shrink-0',
            toast.variant === 'success' && 'text-primary',
            toast.variant === 'error' && 'text-destructive',
            toast.variant === 'info' && 'text-muted-foreground',
          )
        "
        aria-hidden="true"
      />
      <div class="min-w-0 flex-1 space-y-1">
        <p class="text-sm font-medium">{{ toast.title }}</p>
        <p v-if="toast.description" class="text-sm break-words text-muted-foreground">
          {{ toast.description }}
        </p>
      </div>
      <button
        type="button"
        class="rounded-xs text-muted-foreground opacity-70 hover:opacity-100"
        :aria-label="$t('common.close')"
        @click="store.dismiss(toast.id)"
      >
        <X class="size-4" />
      </button>
    </div>
  </section>
</template>
