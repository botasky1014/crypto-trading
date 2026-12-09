import type { RouteRecordRaw, Router } from 'vue-router'
import { createRouter, createWebHistory } from 'vue-router'

import { useAuthStore } from '@/shared/stores/auth'

declare module 'vue-router' {
  interface RouteMeta {
    /** Signed-out users are sent to the Keycloak login first. */
    requiresAuth?: boolean
    /** Only for the `admin` realm role; others see "page not found" (implies requiresAuth). */
    requiresAdmin?: boolean
    /** Locale key of the page title. */
    titleKey?: string
  }
}

export const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'market',
    component: () => import('@/modules/market/views/MarketView.vue'),
    meta: { titleKey: 'pages.market' },
  },
  {
    // The navigation links here; the first default pair.
    path: '/trade',
    redirect: '/trade/BTC-USD',
  },
  {
    path: '/trade/:symbol',
    name: 'trade',
    component: () => import('@/modules/trade/views/TradeView.vue'),
    meta: { requiresAuth: true, titleKey: 'pages.trade' },
  },
  {
    path: '/portfolio',
    name: 'portfolio',
    component: () => import('@/modules/portfolio/views/PortfolioView.vue'),
    meta: { requiresAuth: true, titleKey: 'pages.portfolio' },
  },
  {
    path: '/orders',
    name: 'orders',
    component: () => import('@/modules/orders/views/OrdersView.vue'),
    meta: { requiresAuth: true, titleKey: 'pages.orders' },
  },
  {
    path: '/strategies',
    name: 'strategies',
    component: () => import('@/modules/strategies/views/StrategiesView.vue'),
    meta: { requiresAuth: true, titleKey: 'pages.strategies' },
  },
  {
    path: '/settings',
    name: 'settings',
    component: () => import('@/modules/settings/views/SettingsView.vue'),
    meta: { requiresAuth: true, titleKey: 'pages.settings' },
  },
  {
    path: '/admin',
    redirect: '/admin/platform',
  },
  {
    path: '/admin/platform',
    name: 'admin-platform',
    component: () => import('@/modules/admin/views/PlatformView.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, titleKey: 'pages.adminPlatform' },
  },
  {
    path: '/admin/audit',
    name: 'admin-audit',
    component: () => import('@/modules/admin/views/AuditView.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, titleKey: 'pages.adminAudit' },
  },
  {
    path: '/admin/configs',
    name: 'admin-configs',
    component: () => import('@/modules/admin/views/ConfigsView.vue'),
    meta: { requiresAuth: true, requiresAdmin: true, titleKey: 'pages.adminConfigs' },
  },
  {
    // Redirect URI of the Keycloak login (client `web`).
    path: '/callback',
    name: 'callback',
    component: () => import('@/shared/auth/CallbackView.vue'),
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/shared/components/NotFoundView.vue'),
    meta: { titleKey: 'pages.notFound' },
  },
]

/**
 * Protected pages need a valid session; otherwise go to the login and come back afterwards.
 * Administration pages also need the `admin` role: anyone else gets "page not found" at the same
 * URL, so they do not learn that the page exists (the API answers 403 anyway).
 */
export function installAuthGuard(router: Router) {
  router.beforeEach(async (to) => {
    if (!to.meta.requiresAuth && !to.meta.requiresAdmin) return true
    const auth = useAuthStore()
    if (!auth.isAuthenticated) {
      await auth.login(to.fullPath)
      return false
    }
    if (to.meta.requiresAdmin && !auth.isAdmin) {
      return {
        name: 'not-found',
        params: { pathMatch: to.path.substring(1).split('/') },
        query: to.query,
        hash: to.hash,
        replace: true,
      }
    }
    return true
  })
}

export function createAppRouter(): Router {
  const router = createRouter({
    history: createWebHistory(import.meta.env.BASE_URL),
    routes,
    scrollBehavior: () => ({ top: 0 }),
  })
  installAuthGuard(router)
  return router
}
