<script setup lang="ts">
import { ChevronDown, LogOut, Settings } from '@lucide/vue'
import { computed } from 'vue'
import { useRoute } from 'vue-router'

import { Avatar, AvatarFallback } from '@/shared/components/ui/avatar'
import { Button } from '@/shared/components/ui/button'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/shared/components/ui/dropdown-menu'
import { useAuthStore } from '@/shared/stores/auth'
import { cn } from '@/shared/utils/cn'

const auth = useAuthStore()
const route = useRoute()

const links = [
  { name: 'market', to: '/', labelKey: 'nav.market' },
  { name: 'trade', to: '/trade', labelKey: 'nav.trade' },
  { name: 'portfolio', to: '/portfolio', labelKey: 'nav.portfolio' },
  { name: 'orders', to: '/orders', labelKey: 'nav.orders' },
  { name: 'strategies', to: '/strategies', labelKey: 'nav.strategies' },
  { name: 'settings', to: '/settings', labelKey: 'nav.settings' },
] as const

/** Only administrators see the administration entry (P4-T09). */
const visibleLinks = computed(() =>
  auth.isAdmin
    ? [...links, { name: 'admin', to: '/admin/platform', labelKey: 'nav.admin' } as const]
    : links,
)

function isActive(name: string): boolean {
  return name === 'admin' ? route.path.startsWith('/admin') : route.name === name
}

const initial = computed(() => (auth.username ?? '?').charAt(0).toUpperCase())
</script>

<template>
  <header class="sticky top-0 z-40 border-b bg-background/85 backdrop-blur">
    <div class="mx-auto flex h-16 max-w-6xl items-center gap-6 px-4">
      <RouterLink to="/" class="flex shrink-0 items-center gap-2 font-semibold tracking-tight">
        <span
          class="flex size-8 items-center justify-center rounded-full bg-primary text-primary-foreground"
        >
          <svg
            viewBox="0 0 24 24"
            class="size-4"
            fill="none"
            stroke="currentColor"
            stroke-width="2.5"
            aria-hidden="true"
          >
            <path d="M4 16l5-6 4 4 7-8" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
        </span>
        <span class="hidden sm:inline">{{ $t('app.name') }}</span>
      </RouterLink>

      <nav :aria-label="$t('nav.main')" class="-mx-1 flex min-w-0 flex-1 gap-1 overflow-x-auto">
        <RouterLink
          v-for="link in visibleLinks"
          :key="link.name"
          :to="link.to"
          :class="
            cn(
              'shrink-0 rounded-full px-3 py-1.5 text-sm font-medium text-muted-foreground transition-colors hover:bg-accent hover:text-accent-foreground',
              isActive(link.name) && 'bg-accent text-accent-foreground',
            )
          "
        >
          {{ $t(link.labelKey) }}
        </RouterLink>
      </nav>

      <div class="shrink-0">
        <DropdownMenu v-if="auth.isAuthenticated">
          <DropdownMenuTrigger as-child>
            <Button variant="ghost" class="gap-2 px-2" :aria-label="$t('auth.accountMenu')">
              <Avatar class="size-7">
                <AvatarFallback class="bg-primary text-xs text-primary-foreground">{{
                  initial
                }}</AvatarFallback>
              </Avatar>
              <span class="max-w-32 truncate text-sm" data-testid="username">{{
                auth.username
              }}</span>
              <ChevronDown class="size-4 text-muted-foreground" aria-hidden="true" />
            </Button>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="end" class="w-48">
            <DropdownMenuLabel class="truncate">{{ auth.username }}</DropdownMenuLabel>
            <DropdownMenuSeparator />
            <DropdownMenuItem as-child>
              <RouterLink to="/settings">
                <Settings aria-hidden="true" />
                {{ $t('nav.settings') }}
              </RouterLink>
            </DropdownMenuItem>
            <DropdownMenuItem @select="auth.logout()">
              <LogOut aria-hidden="true" />
              {{ $t('auth.signOut') }}
            </DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
        <Button v-else size="sm" @click="auth.login(route.fullPath)">{{
          $t('auth.signIn')
        }}</Button>
      </div>
    </div>
  </header>
</template>
