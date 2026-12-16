import { authApi } from '@/api/auth'
import { projectApi } from '@/api/projects'
import { useSession } from './session'

/** 拉取当前账号与项目列表并写入会话；失败时由请求层清理令牌并跳转登录 */
export async function loadSession(): Promise<void> {
  const session = useSession()
  try {
    const [user, projects] = await Promise.all([authApi.me(), projectApi.list()])
    session.applyUser(user)
    session.setProjects(projects)
  } catch {
    // 40101 已由请求层清理令牌并跳转登录；其余错误保持现状，由页面按空状态展示
  }
}

/** 应用启动时恢复会话，只执行一次；并发调用共用同一次加载 */
let pending: Promise<void> | null = null

export function bootstrapSession(): Promise<void> {
  if (!pending) {
    pending = (async () => {
      const session = useSession()
      if (session.ready) return
      if (session.token) await loadSession()
      session.ready = true
    })().finally(() => {
      pending = null
    })
  }
  return pending
}

/** 退出登录：先清空本地会话，再吊销刷新令牌 */
export async function logoutSession(): Promise<void> {
  const session = useSession()
  const refreshToken = session.refreshToken
  session.clear()
  if (!refreshToken) return
  try {
    await authApi.logout(refreshToken)
  } catch {
    // 令牌已失效时忽略，退出登录不因接口失败而阻塞
  }
}
