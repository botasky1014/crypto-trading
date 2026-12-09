<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { ApiError } from '@/shared/api/http'
import DiffView from '@/shared/components/DiffView.vue'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Badge } from '@/shared/components/ui/badge'
import { Button } from '@/shared/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Label } from '@/shared/components/ui/label'
import { Skeleton } from '@/shared/components/ui/skeleton'
import { Textarea } from '@/shared/components/ui/textarea'
import { useToastStore } from '@/shared/stores/toasts'
import { formatDateTime } from '@/shared/utils/format'
import { hasChanges, lineDiff } from '@/shared/utils/lineDiff'

import { useConfig, useConfigList, useUpdateConfig } from '../api/configs'
import AdminNav from '../components/AdminNav.vue'

/**
 * `/admin/configs` (admin only, design.md 5.10, 12.1, P6-T09): pick a business config, edit its
 * YAML, see the changes as a diff, give a reason and save. The md5 read with the config is sent
 * back; if someone changed it meanwhile, account answers 409 CONFIG_CHANGED and the admin reloads.
 */
const { locale, t } = useI18n()
const toasts = useToastStore()

const list = useConfigList()
const dataId = ref<string | null>(null)
const config = useConfig(dataId)
const update = useUpdateConfig()

const content = ref('')
const reason = ref('')
const touched = ref(false)

const original = computed(() => config.data.value?.content ?? '')
const diff = computed(() => lineDiff(original.value, content.value))
const changed = computed(() => hasChanges(diff.value))
const reasonMissing = computed(() => reason.value.trim() === '')
const conflict = computed(
  () => update.error.value instanceof ApiError && update.error.value.code === 'CONFIG_CHANGED',
)
const yamlError = computed(() =>
  update.error.value instanceof ApiError && update.error.value.code === 'INVALID_YAML'
    ? update.error.value.detail
    : undefined,
)

// A config read (another one picked, or read again): the editor starts from it.
watch(
  () => config.data.value,
  (value) => {
    content.value = value?.content ?? ''
    reason.value = ''
    touched.value = false
    update.reset()
  },
)

// Unsaved edits block picking another config (save or undo them first).
function pick(id: string) {
  if (!changed.value) dataId.value = id
}

function undo() {
  content.value = original.value
  update.reset()
}

async function reload() {
  await config.refetch()
  content.value = config.data.value?.content ?? ''
  update.reset()
}

function save() {
  touched.value = true
  const value = config.data.value
  if (!dataId.value || !value || !changed.value || reasonMissing.value) return
  update.mutate(
    { dataId: dataId.value, content: content.value, reason: reason.value.trim(), md5: value.md5 },
    {
      onSuccess: (saved) =>
        toasts.show({ variant: 'success', title: t('configs.saved', { dataId: saved.dataId }) }),
    },
  )
}
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ $t('pages.adminConfigs') }}</h1>
    <AdminNav />

    <ErrorAlert v-if="list.isError.value" :error="list.error.value" :retry="() => list.refetch()" />
    <Skeleton v-else-if="list.isPending.value" class="h-10" />
    <div
      v-else
      class="flex flex-wrap gap-2"
      role="group"
      :aria-label="$t('configs.pick')"
      data-testid="config-list"
    >
      <Button
        v-for="item in list.data.value"
        :key="item.dataId"
        size="sm"
        :variant="dataId === item.dataId ? 'default' : 'outline'"
        :aria-pressed="dataId === item.dataId"
        :disabled="changed && dataId !== item.dataId"
        :data-data-id="item.dataId"
        @click="pick(item.dataId)"
        >{{ item.dataId
        }}<Badge v-if="!item.exists" variant="secondary">{{ $t('configs.missing') }}</Badge></Button
      >
    </div>

    <p v-if="changed" class="text-sm text-muted-foreground">{{ $t('configs.unsaved') }}</p>
    <p v-if="!dataId" class="text-muted-foreground">{{ $t('configs.pickHint') }}</p>
    <ErrorAlert
      v-else-if="config.isError.value"
      :error="config.error.value"
      :retry="() => config.refetch()"
    />
    <Skeleton v-else-if="config.isPending.value" class="h-72 rounded-xl" />
    <Card v-else-if="config.data.value">
      <CardHeader>
        <CardTitle class="font-mono">{{ dataId }}</CardTitle>
        <CardDescription>{{
          config.data.value.modifiedAt
            ? $t('configs.modifiedAt', {
                time: formatDateTime(config.data.value.modifiedAt, locale),
              })
            : $t('configs.new')
        }}</CardDescription>
      </CardHeader>
      <CardContent>
        <form class="space-y-4" novalidate @submit.prevent="save">
          <div class="space-y-1">
            <Label for="config-content">{{ $t('configs.content') }}</Label>
            <Textarea
              id="config-content"
              v-model="content"
              class="min-h-72 font-mono text-xs"
              spellcheck="false"
              data-testid="config-content"
            />
          </div>
          <DiffView :lines="diff" :label="$t('configs.preview')" />
          <div class="space-y-1">
            <Label for="config-reason">{{ $t('admin.reason') }}</Label>
            <Textarea
              id="config-reason"
              v-model="reason"
              :aria-invalid="touched && reasonMissing"
              aria-describedby="config-reason-error"
              data-testid="config-reason"
            />
            <p
              v-if="touched && reasonMissing"
              id="config-reason-error"
              class="text-sm text-destructive"
            >
              {{ $t('admin.reasonRequired') }}
            </p>
          </div>
          <ErrorAlert v-if="update.isError.value" :error="update.error.value" />
          <p v-if="yamlError" class="font-mono text-xs text-destructive" data-testid="yaml-error">
            {{ yamlError }}
          </p>
          <div class="flex gap-2">
            <Button
              type="submit"
              :disabled="!changed || update.isPending.value"
              data-testid="config-save"
              >{{ $t('configs.save') }}</Button
            >
            <Button
              type="button"
              variant="outline"
              :disabled="!changed"
              data-testid="config-undo"
              @click="undo"
              >{{ $t('configs.undo') }}</Button
            >
            <Button
              v-if="conflict"
              type="button"
              variant="outline"
              data-testid="config-reload"
              @click="reload"
              >{{ $t('configs.reload') }}</Button
            >
          </div>
        </form>
      </CardContent>
    </Card>
  </section>
</template>
