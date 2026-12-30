import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

/**
 * 产品级文案守卫：页面、弹窗、表格等用户可见模板文字不得出现开发过程编号或过程性表述。
 * 只扫描 <template> 内容；注释与脚本中的工程说明不在此列。
 */
const BANNED =
  /PRD\s*[0-9D]|QDS-FE|ADR-\d+|\bD-\d{2}\b|\bT\d-\d{2}\b|\bST-\d{2}\b|\bPJ-\d{2}\b|待实测|已实测|官方 FAQ|V1 标记/g

function vueFiles(dir: string): string[] {
  const out: string[] = []
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name)
    if (entry.isDirectory()) out.push(...vueFiles(full))
    else if (entry.name.endsWith('.vue')) out.push(full)
  }
  return out
}

function templateOf(source: string): string {
  const match = source.match(/<template>([\s\S]*)<\/template>/)
  return match ? match[1].replace(/<!--[\s\S]*?-->/g, '') : ''
}

describe('产品级文案铁律守卫', () => {
  it('所有页面模板的用户可见文字不含开发过程编号与过程性表述', () => {
    const offenders: string[] = []
    for (const file of vueFiles(join(process.cwd(), 'src'))) {
      const template = templateOf(readFileSync(file, 'utf8'))
      const matches = template.match(BANNED)
      if (matches) offenders.push(`${file}: ${[...new Set(matches)].join('、')}`)
    }
    expect(offenders).toEqual([])
  })
})