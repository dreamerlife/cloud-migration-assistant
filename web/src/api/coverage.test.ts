import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import ts from 'typescript'
import { expect, it } from 'vitest'

// 只豁免有独立消费者或等效数据来源的精确操作。界面分支、权限与路由另由交互测试验收。
const exemptions = {
  'POST /nodes/register': '节点进程注册',
  'GET /public/nodes/install.sh': '节点安装命令',
  'GET /public/nodes/bin/{}': '节点安装脚本',
  'GET /public/agents/install.sh': 'Linux 安装命令',
  'GET /public/agents/install.ps1': 'Windows 安装命令',
  'GET /public/agents/bin/{}': 'Agent 安装脚本',
  'GET /public/agents/ca.crt': 'Agent 注册证书链',
  'GET /projects/{}': '项目设置使用项目列表返回的同一 ProjectResponse'
}

function operation(method: string, path: string) {
  return method.toUpperCase() + ' ' + path.split('?')[0].replace(/^\/api\/v1/, '').replace(/\$?\{[^}]*\}/g, '{}')
}

it('OpenAPI 的每项业务操作都必须有生产调用方或明确豁免', () => {
  const { paths } = JSON.parse(readFileSync('../docs/api/openapi.json', 'utf8'))
  const operations = Object.entries(paths).flatMap(([path, item]) =>
    Object.keys(item as object).filter(m => /^(get|post|put|patch|delete|head|options)$/i.test(m))
      .map(method => operation(method, path)))
  const invoked = new Set<string>()
  const endpoints: [string, string][] = []

  for (const name of readdirSync('src', { recursive: true, encoding: 'utf8' })) {
    if (!/\.(ts|vue)$/.test(name) || /(?:\.(?:test|spec|d)\.ts$|^test\/|^api\/generated\/)/.test(name)) continue
    const raw = readFileSync(join('src', name), 'utf8')
    const code = name.endsWith('.vue') ? raw.match(/<script[^>]*>([\s\S]*?)<\/script>/)?.[1] ?? '' : raw
    const file = ts.createSourceFile(name, code, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
    function visit(node: ts.Node) {
      if (ts.isCallExpression(node)) {
        const callee = node.expression.getText(file)
        if (!name.startsWith('api/') || callee === 'refreshAccessToken') invoked.add(callee)
        const match = /^(?:http|service)\.(get|post|put|patch|delete)$/.exec(callee)
        if (match || callee === 'subscribeStream') {
          const path = node.arguments[0].getText(file).slice(1, -1)
          const method = match?.[1] ?? 'get'
          const field = ts.findAncestor(node, ts.isPropertyAssignment)
          const owner = ts.findAncestor(node, ts.isVariableDeclaration)
          const fn = ts.findAncestor(node, ts.isFunctionDeclaration)
          let consumer = fn?.name?.text
          if (field && owner) consumer = owner.name.getText(file) + '.' + field.name.getText(file)
          if (callee === 'service.post' && path === '/auth/refresh') consumer = 'refreshAccessToken'
          if (consumer) endpoints.push([operation(method, path), consumer])
        }
      }
      ts.forEachChild(node, visit)
    }
    visit(file)
  }
  const covered = endpoints.filter(([, consumer]) => invoked.has(consumer)).map(([key]) => key)
  expect(operations.filter(key => !covered.includes(key) && !(key in exemptions))).toEqual([])
  expect(Object.keys(exemptions).filter(key => !operations.includes(key))).toEqual([])
})
