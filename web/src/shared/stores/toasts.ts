import { defineStore } from 'pinia'
import { ref } from 'vue'

export type ToastVariant = 'success' | 'error' | 'info'

export interface Toast {
  id: number
  variant: ToastVariant
  title: string
  description?: string
}

/** How long a toast stays (ms). */
export const TOAST_DURATION = 6000
/** At most this many at once; older ones go first. */
const MAX_TOASTS = 5

/** Short notices in a corner of the screen (order fills, rejections), shown by ToastViewport. */
export const useToastStore = defineStore('toasts', () => {
  const toasts = ref<Toast[]>([])
  let nextId = 1

  function dismiss(id: number) {
    toasts.value = toasts.value.filter((toast) => toast.id !== id)
  }

  function show(toast: Omit<Toast, 'id'>): number {
    const id = nextId++
    toasts.value = [...toasts.value, { ...toast, id }].slice(-MAX_TOASTS)
    setTimeout(() => dismiss(id), TOAST_DURATION)
    return id
  }

  return { toasts, show, dismiss }
})
