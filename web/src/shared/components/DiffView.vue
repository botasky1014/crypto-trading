<script setup lang="ts">
import { computed } from 'vue'

import { collapse, type DiffLine, hasChanges } from '@/shared/utils/lineDiff'

/**
 * A line diff (config edits, audit before / after, P6-T09): removed lines marked "-", added ones
 * "+", kept ones dimmed. Colors from the tokens (destructive for removed, primary for added); the
 * marks keep it readable without color. Unchanged stretches are collapsed to a few lines of
 * context around each change.
 */
const props = defineProps<{ lines: DiffLine[]; label: string }>()

const changed = computed(() => hasChanges(props.lines))
const shown = computed(() => collapse(props.lines))
const mark = { same: ' ', added: '+', removed: '-' } as const
</script>

<template>
  <figure class="min-w-0 space-y-1">
    <figcaption class="text-sm text-muted-foreground">{{ label }}</figcaption>
    <p v-if="!changed" class="text-sm text-muted-foreground" data-testid="diff-unchanged">
      {{ $t('diff.unchanged') }}
    </p>
    <pre
      v-else
      class="max-h-96 overflow-auto rounded-md border bg-muted/40 p-3 font-mono text-xs leading-5"
      data-testid="diff"
    ><code><span
        v-for="(line, index) in shown"
        :key="index"
        :data-kind="line.kind"
        :class="[
          'block min-w-max whitespace-pre',
          line.kind === 'added' && 'bg-primary/10 text-primary',
          line.kind === 'removed' && 'bg-destructive/10 text-destructive',
          line.kind === 'same' && 'text-muted-foreground',
          line.kind === 'skipped' && 'my-1 text-muted-foreground italic',
        ]"
      >{{
        line.kind === 'skipped'
          ? $t('diff.skipped', { count: line.count }, line.count)
          : `${mark[line.kind]} ${line.text}`
      }}</span></code></pre>
  </figure>
</template>
