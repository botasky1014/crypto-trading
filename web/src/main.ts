import './styles/main.css'

import { QueryClient, VueQueryPlugin } from '@tanstack/vue-query'
import { createPinia } from 'pinia'
import { createApp } from 'vue'

import App from './App.vue'
import { createAppI18n } from './locales'
import { createAppRouter } from './router'
import { createUserManager } from './shared/auth/userManager'
import { useAuthStore } from './shared/stores/auth'
import { usePreferencesStore } from './shared/stores/preferences'

const app = createApp(App)
const pinia = createPinia()
app.use(pinia)

// Start in the last known language, so a reload does not flash the browser language first.
const i18n = createAppI18n(usePreferencesStore(pinia).locale)
app.use(i18n)

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // One retry for network hiccups; API errors (4xx) are final.
      retry: (failureCount, error) =>
        failureCount < 1 &&
        !(error instanceof Error && 'status' in error && Number(error.status) >= 400),
      refetchOnWindowFocus: false,
    },
  },
})
app.use(VueQueryPlugin, { queryClient })

// Restore the session (and connect the HTTP client to its tokens) before the first navigation.
await useAuthStore(pinia).init(createUserManager())
app.use(createAppRouter())

app.mount('#app')
