import zhCN from '@/locales/zh-CN.json'
import { describe, expect, it } from 'vitest'

import { render } from '@/test/render'

import FundingNotice from './FundingNotice.vue'

describe('FundingNotice', () => {
  it('tells a user without funds to contact an administrator, in Chinese', async () => {
    const { wrapper } = await render(
      {
        components: { FundingNotice },
        template: '<FundingNotice status="INSUFFICIENT_PLATFORM_FUNDS" />',
      },
      { locale: 'zh-CN' },
    )

    expect(wrapper.get('[role="status"]').text()).toContain(zhCN.funding.insufficientTitle)
    expect(wrapper.text()).toContain(zhCN.funding.insufficient)
  })

  it('and in English', async () => {
    const { wrapper } = await render(
      {
        components: { FundingNotice },
        template: '<FundingNotice status="INSUFFICIENT_PLATFORM_FUNDS" />',
      },
      { locale: 'en-US' },
    )

    expect(wrapper.text()).toContain('Platform funds are short')
    expect(wrapper.text()).toContain('contact an administrator')
  })

  it.each(['FUNDED', 'PENDING', undefined])('shows nothing for %s', async (status) => {
    const { wrapper } = await render(
      {
        components: { FundingNotice },
        data: () => ({ status }),
        template: '<FundingNotice :status="status" />',
      },
      { locale: 'en-US' },
    )

    expect(wrapper.find('[role="status"]').exists()).toBe(false)
  })
})
