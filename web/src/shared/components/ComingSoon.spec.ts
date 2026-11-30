import zhCN from '@/locales/zh-CN.json'
import { describe, expect, it } from 'vitest'

import { render } from '@/test/render'

import ComingSoon from './ComingSoon.vue'

describe('ComingSoon', () => {
  it('names the page in English', async () => {
    const { wrapper } = await render(
      { components: { ComingSoon }, template: '<ComingSoon page-key="pages.orders" />' },
      { locale: 'en-US' },
    )

    expect(wrapper.get('h1').text()).toBe('Orders')
    expect(wrapper.text()).toContain('Coming soon')
    expect(wrapper.text()).toContain('Orders is not available yet.')
  })

  it('names the page in Chinese', async () => {
    const { wrapper } = await render(
      { components: { ComingSoon }, template: '<ComingSoon page-key="pages.orders" />' },
      { locale: 'zh-CN' },
    )

    expect(wrapper.get('h1').text()).toBe(zhCN.pages.orders)
    expect(wrapper.text()).toContain(zhCN.comingSoon.badge)
    expect(wrapper.text()).toContain(
      zhCN.comingSoon.description.replace('{page}', zhCN.pages.orders),
    )
  })
})
