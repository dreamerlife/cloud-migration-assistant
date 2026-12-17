import { defineConfig, presetAttributify, presetWind4 } from 'unocss'

// 颜色映射到 QDS-FE 变量（DESIGN_SPEC 第 2 章）
export default defineConfig({
  presets: [
    presetWind4({ preflights: { reset: false } }),
    presetAttributify({
      // Element Plus 原生属性与 Uno 工具类同名，不参与属性化解析
      ignoreAttributes: ['placeholder', 'fill', 'opacity', 'stroke-opacity', 'border']
    })
  ],
  theme: {
    colors: {
      theme: 'var(--theme-color)',
      primary: 'var(--art-primary)',
      secondary: 'var(--art-secondary)',
      success: 'var(--art-success)',
      warning: 'var(--art-warning)',
      error: 'var(--art-error)',
      danger: 'var(--art-danger)',
      info: 'var(--art-info)',
      box: 'var(--default-box-color)',
      'g-100': 'var(--art-gray-100)',
      'g-200': 'var(--art-gray-200)',
      'g-300': 'var(--art-gray-300)',
      'g-400': 'var(--art-gray-400)',
      'g-500': 'var(--art-gray-500)',
      'g-600': 'var(--art-gray-600)',
      'g-700': 'var(--art-gray-700)',
      'g-800': 'var(--art-gray-800)',
      'g-900': 'var(--art-gray-900)'
    }
  },
  shortcuts: {
    'flex-c': 'flex items-center',
    'flex-b': 'flex justify-between',
    'flex-cc': 'flex items-center justify-center',
    'flex-cb': 'flex items-center justify-between',
    'tad-200': 'transition-all duration-200',
    'c-p': 'cursor-pointer',
    'border-full-d': 'border border-solid border-[var(--default-border)]',
    'border-b-d': 'border-b border-solid border-[var(--default-border)]',
    'art-card-header': 'flex justify-between pr-6 pb-1',
    'art-card-title-h4': 'text-lg font-medium text-g-900',
    'art-card-title-p': 'mt-1 text-sm text-g-600'
  }
})
