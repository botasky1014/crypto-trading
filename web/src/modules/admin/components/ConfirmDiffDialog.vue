<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/shared/components/ui/dialog'
import { Label } from '@/shared/components/ui/label'
import { Textarea } from '@/shared/components/ui/textarea'
import { useAssetDigits } from '@/shared/composables/useAssetDigits'
import { formatDecimal } from '@/shared/utils/decimal'

import { type ReconcileDiff, useConfirmDiff } from '../api/admin'

/**
 * Confirms a reconciliation difference: books the latest difference to PLATFORM (design.md 5.4.6).
 * The reason is required (checked here and by ledger).
 */
const props = defineProps<{ diff: ReconcileDiff | null }>()
const emit = defineEmits<{ close: [] }>()

const { locale } = useI18n()
const digits = useAssetDigits()
const confirm = useConfirmDiff()
const reason = ref('')
const touched = ref(false)
const reasonMissing = computed(() => reason.value.trim() === '')

watch(
  () => props.diff,
  () => {
    reason.value = ''
    touched.value = false
    confirm.reset()
  },
)

function submit() {
  touched.value = true
  if (!props.diff || reasonMissing.value) return
  confirm.mutate(
    { id: props.diff.id, reason: reason.value.trim() },
    { onSuccess: () => emit('close') },
  )
}
</script>

<template>
  <Dialog :open="diff !== null" @update:open="(open) => !open && emit('close')">
    <DialogContent v-if="diff">
      <DialogHeader>
        <DialogTitle>{{ $t('admin.diffs.confirmTitle', { asset: diff.asset }) }}</DialogTitle>
        <DialogDescription>{{
          $t('admin.diffs.confirmDescription', {
            diff: formatDecimal(diff.diff, digits(diff.asset), locale),
            asset: diff.asset,
          })
        }}</DialogDescription>
      </DialogHeader>
      <form class="space-y-2" novalidate @submit.prevent="submit">
        <Label for="confirm-reason">{{ $t('admin.reason') }}</Label>
        <Textarea
          id="confirm-reason"
          v-model="reason"
          :aria-invalid="touched && reasonMissing"
          aria-describedby="confirm-reason-error"
        />
        <p
          v-if="touched && reasonMissing"
          id="confirm-reason-error"
          class="text-sm text-destructive"
        >
          {{ $t('admin.reasonRequired') }}
        </p>
        <ErrorAlert v-if="confirm.isError.value" :error="confirm.error.value" />
        <DialogFooter>
          <Button type="button" variant="outline" @click="emit('close')">{{
            $t('common.cancel')
          }}</Button>
          <Button type="submit" :disabled="confirm.isPending.value" data-testid="confirm-submit">{{
            $t('admin.diffs.confirm')
          }}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  </Dialog>
</template>
