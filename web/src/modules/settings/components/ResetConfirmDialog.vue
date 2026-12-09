<script setup lang="ts">
import { Button } from '@/shared/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/components/ui/dialog'

/** The second confirmation of a reset: what will happen, then "Reset" or "Cancel". */
defineProps<{ open: boolean; pending: boolean }>()
const emit = defineEmits<{ confirm: []; close: [] }>()
</script>

<template>
  <Dialog :open="open" @update:open="(value) => !value && emit('close')">
    <DialogContent>
      <DialogHeader>
        <DialogTitle>{{ $t('settings.reset.confirmTitle') }}</DialogTitle>
        <DialogDescription>{{ $t('settings.reset.confirmDescription') }}</DialogDescription>
      </DialogHeader>
      <ul class="list-disc space-y-1 pl-5 text-sm">
        <li>{{ $t('settings.reset.effects.orders') }}</li>
        <li>{{ $t('settings.reset.effects.assets') }}</li>
        <li>{{ $t('settings.reset.effects.usd') }}</li>
        <li>{{ $t('settings.reset.effects.limit') }}</li>
      </ul>
      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('close')">{{
          $t('common.cancel')
        }}</Button>
        <Button
          type="button"
          variant="destructive"
          :disabled="pending"
          data-testid="reset-confirm"
          @click="emit('confirm')"
          >{{ $t('settings.reset.confirm') }}</Button
        >
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
