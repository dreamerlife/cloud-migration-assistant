<!-- 采集节点：注册命令、节点列表与在线状态（T1-12，架构 7.3）· @spec QDS-FE v1.1.0 -->
<template>
  <div>
    <div class="flex-cb mb-3">
      <el-tag :type="stateTagType" size="small">{{ stateLabel }}</el-tag>
      <div class="flex-c gap-2">
        <el-button :loading="loading" @click="reload">刷新</el-button>
        <el-button v-perm="'TASK'" type="primary" @click="openRegister">生成注册命令</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="nodes">
      <el-table-column prop="name" label="节点名称" min-width="160" />
      <el-table-column label="模式" width="100">
        <template #default="{ row }">{{ NODE_MODE_NAME[row.mode] ?? '其他' }}</template>
      </el-table-column>
      <el-table-column label="版本" width="110">
        <template #default="{ row }">{{ row.version || '—' }}</template>
      </el-table-column>
      <el-table-column label="在线状态" width="120">
        <template #default="{ row }">
          <el-tag v-if="row.revoked" type="info" size="small">已注销</el-tag>
          <el-tag v-else :type="row.online ? 'success' : 'warning'" size="small">
            {{ row.online ? '在线' : '离线' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="最后心跳" min-width="180">
        <template #default="{ row }">{{ formatTime(row.lastSeen) }}</template>
      </el-table-column>
      <el-table-column label="证书到期" min-width="180">
        <template #default="{ row }">{{ formatTime(row.certExpiresAt) }}</template>
      </el-table-column>
      <el-table-column prop="lastSeq" label="最后序号" width="110" />
      <el-table-column label="操作" width="100" align="right">
        <template #default="{ row }">
          <el-button
            v-perm="'TASK'"
            link
            type="danger"
            :disabled="row.revoked || !session.can('TASK')"
            :title="row.revoked ? '节点已注销' : session.can('TASK') ? '' : DENIED_TITLE"
            @click="revoke(row)"
          >
            注销
          </el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="暂无节点" />
      </template>
    </el-table>

    <!-- ========== 生成注册命令 ========== -->
    <el-dialog v-model="dialogVisible" width="680px">
      <template #header>
        <span class="dialog-title">
          生成注册命令
          <a class="help-icon" href="/help#node-register" target="_blank" rel="noopener" aria-label="使用说明">
            <el-icon><IconQuestion /></el-icon>
          </a>
        </span>
      </template>
      <el-form :model="form" label-width="120px">
        <el-form-item label="节点模式">
          <el-radio-group v-model="form.mode" :disabled="!!result">
            <el-radio-button value="collect">采集</el-radio-button>
            <el-radio-button value="migrate">迁移</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="节点名称" :error="fieldErrors.name">
          <el-input v-model="form.name" maxlength="64" placeholder="web-01" :disabled="!!result" />
        </el-form-item>
        <el-form-item :error="fieldErrors.grpcAddress">
          <template #label>
            <span class="label-with-tip">
              节点接入地址
              <el-tooltip
                v-if="infoLoaded && !configuredAddress"
                content="控制台未配置接入地址，请填写节点可达的 gRPC 地址"
                placement="top"
              >
                <el-icon class="tip-icon"><IconQuestion /></el-icon>
              </el-tooltip>
            </span>
          </template>
          <el-input v-model="form.grpcAddress" placeholder="host:port" :disabled="!!result" />
        </el-form-item>
        <el-form-item v-if="form.mode === 'collect'" :error="fieldErrors.agentAdvertiseAddr">
          <template #label>
            <span class="label-with-tip">
              Agent 接入地址
              <el-tooltip content="留空自动探测。多网卡或地址映射时，填写目标主机可访问的地址和端口" placement="top">
                <el-icon class="tip-icon"><IconQuestion /></el-icon>
              </el-tooltip>
            </span>
          </template>
          <el-input
            v-model="form.agentAdvertiseAddr"
            maxlength="255"
            placeholder="自动探测，如 10.0.0.9:8443"
            :disabled="!!result"
          />
        </el-form-item>
        <el-form-item label="控制台证书">
          <el-checkbox v-model="form.insecure" :disabled="!!result">节点安装与注册时跳过校验</el-checkbox>
          <el-checkbox v-if="form.mode === 'collect'" v-model="form.agentInstallInsecure" :disabled="!!result">
            Linux Agent 批量下载时跳过校验
          </el-checkbox>
        </el-form-item>
      </el-form>

      <template v-if="result">
        <div class="flex-c gap-2 mb-2">
          <span class="meta">有效期至 {{ formatTime(result.expiresAt) }}</span>
          <el-tooltip content="注册令牌只显示一次，24 小时内单次有效" placement="top">
            <el-icon class="tip-icon"><IconQuestion /></el-icon>
          </el-tooltip>
        </div>
        <el-input :model-value="command" type="textarea" :rows="10" readonly />
        <div class="flex-c gap-2 mt-2">
          <el-button type="primary" @click="copy(command)">复制命令</el-button>
        </div>
      </template>

      <template #footer>
        <el-button @click="closeRegister">{{ result ? '完成' : '取消' }}</el-button>
        <el-button v-if="!result" type="primary" :loading="creating" @click="create">生成</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
  import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
  import dayjs from 'dayjs'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import { ElMessageBox } from 'element-plus/es/components/message-box/index'
  import IconQuestion from '~icons/ri/question-line'
  import { nodeApi, NODE_MODE_NAME, type NodeInfo, type NodeMode, type RegistrationToken } from '@/api/nodes'
  import { subscribeNodeStream, type StreamState } from '@/api/stream'
  import { DENIED_TITLE } from '@/directives/perm'
  import { useSession } from '@/stores/session'

  const session = useSession()

  const nodes = ref<NodeInfo[]>([])
  const loading = ref(false)
  const streamState = ref<StreamState>('connecting')

  const STATE_LABEL: Record<StreamState, string> = {
    connecting: '正在连接实时推送',
    open: '实时推送已连接',
    reconnecting: '实时推送重连中',
    closed: '实时推送已断开'
  }
  const stateLabel = computed(() => STATE_LABEL[streamState.value])
  const stateTagType = computed(() =>
    streamState.value === 'open' ? 'success' : streamState.value === 'closed' ? 'danger' : 'info'
  )

  async function reload() {
    if (!session.projectId) {
      nodes.value = []
      return
    }
    loading.value = true
    try {
      nodes.value = await nodeApi.list(session.projectId)
    } finally {
      loading.value = false
    }
  }

  // ---------- 实时推送 ----------
  let stopStream: (() => void) | null = null

  function stopSubscription() {
    stopStream?.()
    stopStream = null
  }

  function startSubscription(projectId: string) {
    stopSubscription()
    streamState.value = 'connecting'
    stopStream = subscribeNodeStream(projectId, (list) => (nodes.value = list), {
      onStateChange: (state) => (streamState.value = state)
    })
  }

  watch(
    () => session.projectId,
    (projectId) => {
      if (!projectId) {
        stopSubscription()
        nodes.value = []
        return
      }
      void reload()
      startSubscription(projectId)
    },
    { immediate: true }
  )

  onBeforeUnmount(stopSubscription)

  // ---------- 注册命令 ----------
  const dialogVisible = ref(false)
  const creating = ref(false)
  const infoLoaded = ref(false)
  const configuredAddress = ref('')
  const result = ref<RegistrationToken | null>(null)
  const fieldErrors = ref<Record<string, string>>({})
  const form = reactive({
    agentInstallInsecure: false,
    mode: 'collect' as NodeMode,
    name: '',
    grpcAddress: '',
    agentAdvertiseAddr: '',
    insecure: false
  })

  const AGENT_ADVERTISE_ADDR = /^[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?:[0-9]{1,5}$/

  function validAgentAdvertiseAddr(value: string): boolean {
    if (!AGENT_ADVERTISE_ADDR.test(value)) return false
    const port = Number(value.slice(value.lastIndexOf(':') + 1))
    return Number.isInteger(port) && port >= 1 && port <= 65535
  }

  function shellQuote(value: string): string {
    return `'${value.replace(/'/g, "'\\''")}'`
  }

  const command = computed(() => {
    if (!result.value) return ''
    const consoleOrigin = typeof window === 'undefined' ? '' : window.location.origin
    const scriptUrl = `${consoleOrigin}/api/v1/public/nodes/install.sh`
    const curlFlags = form.insecure ? '-fsSL -k' : '-fsSL'
    const advertiseAddr = form.mode === 'collect' ? form.agentAdvertiseAddr.trim() : ''
    const lines = [
      `f=$(mktemp) && curl ${curlFlags} ${shellQuote(scriptUrl)} -o "$f" && bash "$f" \\`,
      `  --token ${shellQuote(result.value.token)} \\`,
      `  --console ${shellQuote(consoleOrigin)} \\`,
      `  --grpc-addr ${shellQuote(form.grpcAddress.trim())} \\`,
      `  --name ${shellQuote(form.name.trim())} \\`,
      `  --mode ${shellQuote(form.mode)} \\`,
      ...(advertiseAddr ? [`  --agent-advertise-addr ${shellQuote(advertiseAddr)} \\`] : []),
      '  --config /etc/cma/node.yaml \\',
      '  --data-dir /var/lib/cma'
    ]
    if (form.mode === 'collect' && form.agentInstallInsecure) {
      lines[lines.length - 1] += ' \\'
      lines.push('  --agent-install-insecure')
    }
    if (form.insecure) {
      lines[lines.length - 1] += ' \\'
      lines.push('  --insecure')
    }
    lines.push('rm -f "$f"')
    return lines.join('\n')
  })

  async function openRegister() {
    form.mode = 'collect'
    form.name = ''
    form.grpcAddress = ''
    form.agentAdvertiseAddr = ''
    form.insecure = false
    form.agentInstallInsecure = false
    fieldErrors.value = {}
    result.value = null
    infoLoaded.value = false
    configuredAddress.value = ''
    dialogVisible.value = true
    if (!session.projectId) return
    try {
      const info = await nodeApi.registrationInfo(session.projectId)
      configuredAddress.value = info.grpcAddress ?? ''
      form.grpcAddress = configuredAddress.value
    } catch {
      // 读取失败时由工程师手工填写
    } finally {
      infoLoaded.value = true
    }
  }

  function closeRegister() {
    dialogVisible.value = false
    result.value = null
  }

  async function create() {
    if (!session.projectId || creating.value) return
    const errors: Record<string, string> = {}
    if (!form.name.trim()) errors.name = '请填写节点名称'
    if (!form.grpcAddress.trim()) errors.grpcAddress = '请填写节点接入地址'
    const advertiseAddr = form.mode === 'collect' ? form.agentAdvertiseAddr.trim() : ''
    if (advertiseAddr && !validAgentAdvertiseAddr(advertiseAddr)) {
      errors.agentAdvertiseAddr = '格式不正确，如 10.0.0.9:8443'
    }
    fieldErrors.value = errors
    if (Object.keys(errors).length) return

    creating.value = true
    try {
      result.value = await nodeApi.createToken(session.projectId, form.mode)
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '生成注册命令失败')
    } finally {
      creating.value = false
    }
  }

  async function revoke(row: NodeInfo) {
    if (!session.projectId || row.revoked) return
    const confirmed = await ElMessageBox.confirm(`确认注销节点 ${row.name}？`, '注销节点', {
      type: 'warning'
    })
      .then(() => true)
      .catch(() => false)
    if (!confirmed) return
    try {
      await nodeApi.revoke(session.projectId, row.id)
      ElMessage.success('节点已注销')
      await reload()
    } catch {
      // 错误提示由请求层统一给出
    }
  }

  async function copy(text: string) {
    try {
      await navigator.clipboard?.writeText(text)
      ElMessage.success('已复制')
    } catch {
      ElMessage.error('复制失败')
    }
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>

<style scoped lang="scss">
  .meta {
    font-size: 12px;
    color: var(--art-gray-600);
  }

  .dialog-title {
    display: inline-flex;
    gap: 4px;
    align-items: center;
    font-size: 18px;
    color: var(--art-gray-900);
  }

  .label-with-tip {
    display: inline-flex;
    gap: 4px;
    align-items: center;
  }

  .help-icon,
  .tip-icon {
    display: inline-flex;
    align-items: center;
    color: var(--art-gray-500);
    cursor: pointer;

    &:hover {
      color: var(--theme-color);
    }
  }
</style>
