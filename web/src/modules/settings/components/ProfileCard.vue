<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import type { Me } from '@/shared/api/me'
import { Badge } from '@/shared/components/ui/badge'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { formatDate } from '@/shared/utils/format'

const props = defineProps<{ me: Me }>()
const { locale } = useI18n()

const memberSince = computed(() => formatDate(props.me.createdAt, locale.value))
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle>{{ $t('settings.profile.title') }}</CardTitle>
      <CardDescription>{{ $t('settings.profile.description') }}</CardDescription>
    </CardHeader>
    <CardContent>
      <dl class="grid gap-4 sm:grid-cols-2">
        <div>
          <dt class="text-sm text-muted-foreground">{{ $t('settings.profile.username') }}</dt>
          <dd class="font-medium" data-testid="profile-username">
            {{ me.username ?? $t('settings.profile.notProvided') }}
          </dd>
        </div>
        <div>
          <dt class="text-sm text-muted-foreground">{{ $t('settings.profile.email') }}</dt>
          <dd class="font-medium" data-testid="profile-email">
            {{ me.email ?? $t('settings.profile.notProvided') }}
          </dd>
        </div>
        <div>
          <dt class="text-sm text-muted-foreground">{{ $t('settings.profile.memberSince') }}</dt>
          <dd class="font-medium">{{ memberSince }}</dd>
        </div>
        <div>
          <dt class="text-sm text-muted-foreground">{{ $t('settings.profile.status') }}</dt>
          <dd>
            <Badge variant="secondary">{{ $t(`settings.status.${me.status}`) }}</Badge>
          </dd>
        </div>
        <div class="sm:col-span-2">
          <dt class="text-sm text-muted-foreground">{{ $t('settings.profile.userId') }}</dt>
          <dd class="font-mono text-sm break-all">{{ me.userId }}</dd>
        </div>
      </dl>
    </CardContent>
  </Card>
</template>
