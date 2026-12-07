import zhCN from '@/locales/zh-CN.json'
import { describe, expect, it, vi } from 'vitest'

import { useAuthStore } from '@/shared/stores/auth'
import { signIn } from '@/test/auth'
import { render } from '@/test/render'

import AppHeader from './AppHeader.vue'

describe('AppHeader', () => {
  it('shows the navigation in English', async () => {
    const { wrapper } = await render(AppHeader, { locale: 'en-US' })

    const nav = wrapper.get('nav').text()
    for (const label of ['Market', 'Trade', 'Portfolio', 'Orders', 'Strategies', 'Settings']) {
      expect(nav).toContain(label)
    }
  })

  it('shows the navigation in Chinese', async () => {
    const { wrapper } = await render(AppHeader, { locale: 'zh-CN' })

    const nav = wrapper.get('nav').text()
    const adminOnly = [zhCN.nav.main, zhCN.nav.admin]
    for (const label of Object.values(zhCN.nav).filter((l) => !adminOnly.includes(l))) {
      expect(nav).toContain(label)
    }
    expect(wrapper.text()).toContain(zhCN.auth.signIn)
  })

  it('offers sign-in when signed out, coming back to the current page', async () => {
    const { wrapper } = await render(AppHeader, { path: '/?tab=new' })
    const login = vi.spyOn(useAuthStore(), 'login').mockResolvedValue()

    await wrapper.get('button').trigger('click')

    expect(login).toHaveBeenCalledWith('/?tab=new')
  })

  it('shows the username when signed in', async () => {
    const { wrapper } = await render(AppHeader)
    signIn('alice')
    await wrapper.vm.$nextTick()

    expect(wrapper.get('[data-testid="username"]').text()).toBe('alice')
    expect(wrapper.text()).not.toContain('Sign in')
  })

  it('marks the current page', async () => {
    const { wrapper } = await render(AppHeader, { path: '/' })

    const active = wrapper.findAll('nav a').filter((a) => a.classes().includes('bg-accent'))
    expect(active.map((a) => a.text())).toEqual(['Market'])
  })

  it('shows the admin entry only to administrators', async () => {
    const { wrapper } = await render(AppHeader, { locale: 'en-US' })
    signIn('alice')
    await wrapper.vm.$nextTick()
    expect(wrapper.find('a[href="/admin/platform"]').exists()).toBe(false)

    signIn('root', ['user', 'admin'])
    await wrapper.vm.$nextTick()
    expect(wrapper.get('a[href="/admin/platform"]').text()).toBe('Admin')
  })
})
