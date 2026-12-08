import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import type { Component } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'

import { type AppLocale, createAppI18n } from '@/locales'
import { installAuthGuard, routes } from '@/router'

import { signIn } from './auth'

export interface RenderOptions {
  locale?: AppLocale
  path?: string
  /** Sign in before navigating (pages with `requiresAuth`). */
  signedIn?: boolean
  /** Props of the mounted component. */
  props?: Record<string, unknown>
}

/** Mounts a component with the app's plugins (Pinia, vue-i18n, TanStack Query, router). */
export async function render(component: Component, options: RenderOptions = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  if (options.signedIn) signIn()
  const i18n = createAppI18n(options.locale ?? 'en-US')
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  const router = createRouter({ history: createMemoryHistory(), routes })
  installAuthGuard(router)
  await router.push(options.path ?? '/')
  await router.isReady()

  const wrapper = mount(component, {
    props: options.props,
    global: { plugins: [pinia, i18n, router, [VueQueryPlugin, { queryClient }]] },
    attachTo: document.body,
  })
  return { wrapper, pinia, i18n, router, queryClient }
}
