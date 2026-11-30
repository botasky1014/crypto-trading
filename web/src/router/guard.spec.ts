import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h } from 'vue'
import { RouterView } from 'vue-router'

import { useAuthStore } from '@/shared/stores/auth'
import { signIn } from '@/test/auth'
import { render } from '@/test/render'

const Shell = defineComponent({ render: () => h(RouterView) })

describe('auth guard', () => {
  it('sends signed-out users to the login and remembers the page', async () => {
    const { router } = await render(Shell, { path: '/' })
    const login = vi.spyOn(useAuthStore(), 'login').mockResolvedValue()

    await router.push('/settings')

    expect(login).toHaveBeenCalledWith('/settings')
    expect(router.currentRoute.value.path).toBe('/')
  })

  it('lets signed-in users through', async () => {
    const { router } = await render(Shell, { path: '/' })
    signIn()

    await router.push('/orders')

    expect(router.currentRoute.value.path).toBe('/orders')
  })

  it('keeps public pages public', async () => {
    const { router } = await render(Shell, { path: '/404-page' })
    const login = vi.spyOn(useAuthStore(), 'login').mockResolvedValue()

    await router.push('/')

    expect(login).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/')
  })
})
