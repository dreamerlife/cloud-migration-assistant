import { http } from './http'
import type { components } from './generated/schema'

/** 资产清单导入接口（T3-09）；类型来自 docs/api/openapi.json 生成合同 */
export type InventoryImportSummary = components['schemas']['SummaryResult']
export type InventoryImportApplyResult = components['schemas']['ApplyResult']
export type InventoryImportDecision = components['schemas']['ApplyDecision']
export type InventoryImportDiffItem = components['schemas']['DiffItem']
export type InventoryImportFieldConflict = components['schemas']['FieldConflict']

export type InventoryDiffCategory = 'matched' | 'uncollected' | 'extra' | 'conflict'
export type InventoryConflictChoice = 'collected' | 'import'

export const INVENTORY_CATEGORY_LABEL: Record<InventoryDiffCategory, string> = {
  matched: '已匹配',
  uncollected: '清单有未采集',
  extra: '已采集清单无',
  conflict: '字段冲突'
}

export const INVENTORY_FIELD_LABEL: Record<string, string> = {
  hostname: '主机名',
  app_name: '所属应用'
}

export const INVENTORY_CHOICE_LABEL: Record<InventoryConflictChoice, string> = {
  collected: '采集值',
  import: '清单值'
}

export const inventoryImportApi = {
  downloadTemplate: () => http.get<Blob>('/templates/inventory', { responseType: 'blob' }),
  upload: (projectId: string, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return http.post<InventoryImportSummary>(`/projects/${projectId}/inventory-imports`, form)
  },
  apply: (projectId: string, importId: string, decisions: InventoryImportDecision[]) =>
    http.post<InventoryImportApplyResult>(`/projects/${projectId}/inventory-imports/${importId}/apply`, {
      decisions
    })
}
