import { ElMessage } from 'element-plus/es/components/message/index'

export function activationLink(path: string): string {
  return new URL(path, window.location.origin).href
}

export async function copy(text: string) {
  if (!navigator.clipboard?.writeText) {
    ElMessage.error('无法自动复制，请手动复制')
    return
  }
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动复制')
  }
}
