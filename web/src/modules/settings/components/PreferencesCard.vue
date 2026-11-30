<script setup lang="ts">
import { Check, LoaderCircle, TrendingDown, TrendingUp } from '@lucide/vue'
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import type { Language, Preferences, PriceColor, Theme } from '@/shared/api/me'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Label } from '@/shared/components/ui/label'
import { RadioGroup, RadioGroupItem } from '@/shared/components/ui/radio-group'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { formatSignedPercent } from '@/shared/utils/format'

import { useUpdatePreferences } from '../api/useUpdatePreferences'

/** Radio value for "not chosen" (null in the API). */
const FOLLOW = 'FOLLOW'

const store = usePreferencesStore()
const { locale } = useI18n()
const update = useUpdatePreferences()

const languageOptions = [
  { value: FOLLOW, labelKey: 'settings.language.followBrowser' },
  { value: 'zh-CN', labelKey: 'settings.language.zhCN' },
  { value: 'en-US', labelKey: 'settings.language.enUS' },
] as const
const themeOptions = [
  { value: FOLLOW, labelKey: 'settings.theme.followSystem' },
  { value: 'LIGHT', labelKey: 'settings.theme.LIGHT' },
  { value: 'DARK', labelKey: 'settings.theme.DARK' },
] as const
const priceColorOptions = [
  { value: 'RED_UP', labelKey: 'settings.priceColor.RED_UP' },
  { value: 'GREEN_UP', labelKey: 'settings.priceColor.GREEN_UP' },
] as const

function save(change: Partial<Preferences>) {
  update.mutate({ ...store.preferences, ...change })
}

const language = computed({
  get: () => store.preferences.language ?? FOLLOW,
  set: (value: string) => save({ language: value === FOLLOW ? null : (value as Language) }),
})
const theme = computed({
  get: () => store.preferences.theme ?? FOLLOW,
  set: (value: string) => save({ theme: value === FOLLOW ? null : (value as Theme) }),
})
const priceColor = computed({
  get: () => store.preferences.priceColor,
  set: (value: string) => save({ priceColor: value as PriceColor }),
})

/** Sample changes shown in the chosen colors. */
const risingSample = computed(() => formatSignedPercent(0.0235, locale.value))
const fallingSample = computed(() => formatSignedPercent(-0.0108, locale.value))

const groups = computed(() => [
  {
    id: 'language',
    labelKey: 'settings.language.label',
    model: language,
    options: languageOptions,
  },
  { id: 'theme', labelKey: 'settings.theme.label', model: theme, options: themeOptions },
])
</script>

<template>
  <Card>
    <CardHeader class="flex flex-row items-start justify-between gap-4">
      <div class="space-y-1.5">
        <CardTitle>{{ $t('settings.preferences.title') }}</CardTitle>
        <CardDescription>{{ $t('settings.preferences.description') }}</CardDescription>
      </div>
      <span class="flex items-center gap-1.5 text-sm text-muted-foreground" aria-live="polite">
        <template v-if="update.isPending.value">
          <LoaderCircle class="size-4 animate-spin" aria-hidden="true" />
          {{ $t('settings.preferences.saving') }}
        </template>
        <template v-else-if="update.isSuccess.value">
          <Check class="size-4" aria-hidden="true" />
          {{ $t('settings.preferences.saved') }}
        </template>
      </span>
    </CardHeader>
    <CardContent class="space-y-8">
      <ErrorAlert v-if="update.isError.value" :error="update.error.value" />

      <fieldset v-for="group in groups" :key="group.id" class="space-y-3">
        <legend class="mb-3 text-sm font-medium">{{ $t(group.labelKey) }}</legend>
        <RadioGroup v-model="group.model.value" class="grid gap-2 sm:grid-cols-3">
          <Label
            v-for="option in group.options"
            :key="option.value"
            :for="`${group.id}-${option.value}`"
            class="flex cursor-pointer items-center gap-3 rounded-md border px-4 py-3 font-normal has-[[data-state=checked]]:border-primary has-[[data-state=checked]]:bg-accent"
          >
            <RadioGroupItem :id="`${group.id}-${option.value}`" :value="option.value" />
            {{ $t(option.labelKey) }}
          </Label>
        </RadioGroup>
      </fieldset>

      <fieldset class="space-y-3">
        <legend class="mb-3 text-sm font-medium">{{ $t('settings.priceColor.label') }}</legend>
        <RadioGroup v-model="priceColor" class="grid gap-2 sm:grid-cols-2">
          <Label
            v-for="option in priceColorOptions"
            :key="option.value"
            :for="`price-color-${option.value}`"
            class="flex cursor-pointer items-center gap-3 rounded-md border px-4 py-3 font-normal has-[[data-state=checked]]:border-primary has-[[data-state=checked]]:bg-accent"
          >
            <RadioGroupItem :id="`price-color-${option.value}`" :value="option.value" />
            {{ $t(option.labelKey) }}
          </Label>
        </RadioGroup>
        <div class="flex gap-6 text-sm tabular-nums" data-testid="price-color-preview">
          <span class="flex items-center gap-1.5 text-up">
            <TrendingUp class="size-4" aria-hidden="true" />
            {{ $t('settings.priceColor.rising') }} {{ risingSample }}
          </span>
          <span class="flex items-center gap-1.5 text-down">
            <TrendingDown class="size-4" aria-hidden="true" />
            {{ $t('settings.priceColor.falling') }} {{ fallingSample }}
          </span>
        </div>
      </fieldset>
    </CardContent>
  </Card>
</template>
