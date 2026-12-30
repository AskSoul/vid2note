import js from '@eslint/js'
import pluginVue from 'eslint-plugin-vue'
import tseslint from 'typescript-eslint'
import globals from 'globals'

/**
 * 存量代码量较大（54k 行），历史风格不统一：
 * - 语法级错误 / Vue essential 规则保持 error；
 * - 造型类、显式 any、未使用变量等降为 warn，不阻塞 CI；
 * - 新增/改动的文件请尽量把 warning 清零。
 */
export default [
  { ignores: ['dist/**', 'node_modules/**', 'public/**', 'vite.config.ts', 'eslint.config.js'] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  ...pluginVue.configs['flat/essential'],
  {
    files: ['src/**/*.{ts,vue}'],
    languageOptions: {
      globals: { ...globals.browser, ...globals.node },
    },
    rules: {
      'no-unused-vars': 'off',
      '@typescript-eslint/no-unused-vars': ['error', { args: 'none', varsIgnorePattern: '^_' }],
      // 存量显式 any 由 check-agents 的 any 计数棘轮按文件管控（scripts/agents/scan-any.mjs，只减不增），故此处不开启
      '@typescript-eslint/no-explicit-any': 'off',
      '@typescript-eslint/no-empty-object-type': 'off',
      '@typescript-eslint/no-unused-expressions': 'off',
      '@typescript-eslint/no-require-imports': 'off',
      '@typescript-eslint/ban-ts-comment': 'off',
      'no-empty': ['error', { allowEmptyCatch: true }],
      'no-cond-assign': 'off',
      // TS 已负责未定义符号检查；正则里的控制字符是文本清洗的刻意写法
      'no-undef': 'off',
      'no-control-regex': 'error',
      'no-irregular-whitespace': 'off',
      'no-useless-escape': 'error',
      'prefer-const': 'error',
      'vue/multi-word-component-names': 'off',
      'vue/no-reserved-component-names': 'off',
      'vue/no-unused-vars': 'off',
      'vue/no-v-html': 'off',
      'vue/no-mutating-props': 'error',
      'vue/no-side-effects-in-computed-properties': 'error',
      'vue/require-valid-default-prop': 'off',
    },
  },
  {
    files: ['src/**/*.vue'],
    languageOptions: {
      parserOptions: {
        parser: tseslint.parser,
        extraFileExtensions: ['.vue'],
      },
    },
  },
]
