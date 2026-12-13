import vueI18n from '@intlify/eslint-plugin-vue-i18n'
import skipFormatting from '@vue/eslint-config-prettier/skip-formatting'
import { defineConfigWithVueTs, vueTsConfigs } from '@vue/eslint-config-typescript'
import pluginVue from 'eslint-plugin-vue'

export default defineConfigWithVueTs(
  {
    name: 'app/files-to-lint',
    files: ['**/*.{ts,mts,tsx,vue}'],
  },
  {
    name: 'app/files-to-ignore',
    // Playwright output (pnpm e2e) is generated and git-ignored, like in .prettierignore.
    ignores: ['**/dist/**', '**/coverage/**', 'node_modules/**', 'test-results/**', 'playwright-report/**'],
  },
  pluginVue.configs['flat/recommended'],
  vueTsConfigs.recommended,
  // design.md 12.4: no hard-coded text in components; every text comes from the locale files.
  ...vueI18n.configs.recommended,
  {
    name: 'app/i18n',
    settings: {
      'vue-i18n': {
        localeDir: './src/locales/*.json',
        messageSyntaxVersion: '^11.0.0',
      },
    },
    rules: {
      '@intlify/vue-i18n/no-raw-text': [
        'error',
        {
          // Symbols that are not words in any language.
          ignorePattern: '^[-#:()&·/|+×%.,\\s]+$',
        },
      ],
      '@intlify/vue-i18n/no-missing-keys': 'error',
      // Keys built at runtime (errors.<code>) are not visible to the rule.
      '@intlify/vue-i18n/no-dynamic-keys': 'off',
      '@intlify/vue-i18n/no-unused-keys': 'off',
    },
  },
  {
    name: 'app/shadcn-ui',
    // Generated shadcn-vue components: kept as generated, they contain no text.
    files: ['src/shared/components/ui/**'],
    rules: {
      'vue/require-default-prop': 'off',
      'vue/multi-word-component-names': 'off',
    },
  },
  skipFormatting,
)
