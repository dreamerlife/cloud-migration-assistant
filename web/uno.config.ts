import { defineConfig, presetUno } from 'unocss'

// 颜色映射到 QDS-FE 变量（DESIGN_SPEC 第 2 章）
export default defineConfig({
  presets: [presetUno()],
  theme: {
    colors: {
      theme: 'var(--theme-color)', box: 'var(--default-box-color)',
      'g-100': 'var(--art-gray-100)', 'g-200': 'var(--art-gray-200)', 'g-300': 'var(--art-gray-300)', 'g-400': 'var(--art-gray-400)',
      'g-500': 'var(--art-gray-500)', 'g-600': 'var(--art-gray-600)', 'g-700': 'var(--art-gray-700)', 'g-800': 'var(--art-gray-800)', 'g-900': 'var(--art-gray-900)'
    }
  },
  shortcuts: { 'flex-c': 'flex items-center', 'flex-cb': 'flex items-center justify-between', 'c-p': 'cursor-pointer' }
})
