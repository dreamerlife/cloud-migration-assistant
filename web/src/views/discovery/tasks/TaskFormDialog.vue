<!-- 新建采集任务弹窗（T2-10、T3-10）：SSH / WinRM / Agent / 云 API · @spec QDS-FE v1.1.0 -->
<template>
  <el-dialog
    v-model="visible"
    title="新建采集任务"
    width="720px"
    :close-on-click-modal="false"
    @closed="onClosed"
  >
    <el-form :model="form" label-width="110px">
      <el-form-item v-if="isDirectMethod" label="任务名称" :error="fieldErrors.name">
        <el-input v-model="form.name" maxlength="128" placeholder="生产采集" autocomplete="off" />
      </el-form-item>
      <el-form-item label="采集方式">
        <el-radio-group v-model="form.method">
          <el-radio-button value="ssh">SSH</el-radio-button>
          <el-radio-button value="winrm">WinRM</el-radio-button>
          <el-radio-button value="agent">Agent</el-radio-button>
          <el-radio-button value="cloud_api">云 API</el-radio-button>
        </el-radio-group>
      </el-form-item>

      <!-- SSH / WinRM -->
      <template v-if="isDirectMethod">
        <el-form-item label="采集模式">
          <el-radio-group v-model="form.samplingEnabled">
            <el-radio-button :value="false">单次配置采集</el-radio-button>
            <el-radio-button :value="true">配置及性能采集</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="采集节点" :error="fieldErrors.nodeId">
          <el-select v-model="form.nodeId" class="w-full" placeholder="选择节点">
            <el-option
              v-for="node in collectNodes"
              :key="node.id"
              :label="node.online ? node.name : `${node.name}（离线）`"
              :value="node.id"
              :disabled="!node.online"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="目标" :error="fieldErrors.targets">
          <el-input
            v-model="form.targetsText"
            type="textarea"
            :rows="4"
            placeholder="10.0.0.1, 10.0.0.0/24, web-01"
          />
        </el-form-item>
        <el-form-item label="凭据" :error="fieldErrors.credentialAlias">
          <div class="field-row">
            <el-select v-model="form.credentialAlias" class="field-grow" placeholder="选择凭据">
              <el-option
                v-for="credential in mainCredentialOptions"
                :key="credential.alias"
                :label="credential.alias"
                :value="credential.alias"
                :disabled="credentialDisabled(credential)"
                :title="credentialDisabledTitle(credential)"
              />
            </el-select>
            <el-button
              :disabled="!form.nodeId"
              :title="form.nodeId ? '' : '请先选择采集节点'"
              @click="openCredential"
            >
              录入凭据
            </el-button>
          </div>
        </el-form-item>
        <el-form-item v-if="form.method === 'ssh'" label="跳板机" :error="fieldErrors.jumpHosts">
          <div class="jump-list">
            <div v-for="(jump, index) in form.jumpHosts" :key="index" class="jump-row">
              <el-input v-model="jump.address" placeholder="host:port" />
              <el-select v-model="jump.credentialAlias" class="jump-credential" placeholder="凭据">
                <el-option
                  v-for="credential in jumpCredentialOptions"
                  :key="credential.alias"
                  :label="credential.alias"
                  :value="credential.alias"
                  :disabled="credentialDisabled(credential)"
                  :title="credentialDisabledTitle(credential)"
                />
              </el-select>
              <el-button link type="danger" title="移除" aria-label="移除跳板机" @click="removeJump(index)">
                <el-icon><IconDelete /></el-icon>
              </el-button>
            </div>
            <el-button :disabled="form.jumpHosts.length >= 8" @click="addJump">添加跳板机</el-button>
          </div>
        </el-form-item>
        <el-form-item label="采集项" :error="fieldErrors.items">
          <el-checkbox-group v-model="form.items">
            <el-checkbox v-for="item in COLLECT_ITEM_OPTIONS" :key="item.value" :value="item.value">
              {{ item.label }}
            </el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item v-if="form.samplingEnabled" label="性能周期" :error="fieldErrors.perfDays">
          <el-radio-group v-model="form.perfDays">
            <el-radio-button :value="7">7 天</el-radio-button>
            <el-radio-button :value="14">14 天</el-radio-button>
            <el-radio-button :value="30">30 天</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="并发" :error="fieldErrors.concurrency">
          <el-input-number v-model="form.concurrency" :min="1" :max="200" />
        </el-form-item>
      </template>

      <!-- Agent -->
      <template v-else-if="form.method === 'agent'">
        <el-form-item label="安装方式">
          <el-radio-group v-model="form.agentMode" :disabled="!!tokenResult || !!deployResult">
            <el-radio-button value="command">一键安装命令</el-radio-button>
            <el-radio-button value="deploy">批量下发</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <template v-if="form.agentMode === 'command'">
          <el-form-item v-if="agentTarget" label="目标主机">{{ agentTarget.target }}</el-form-item>
          <el-form-item label="采集节点" :error="fieldErrors.nodeId">
            <el-select
              v-model="form.nodeId"
              class="w-full"
              placeholder="默认"
              clearable
              :disabled="!!tokenResult"
            >
              <el-option v-for="node in collectNodes" :key="node.id" :label="node.name" :value="node.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="最大使用次数" :error="fieldErrors.maxUses">
            <el-input-number v-model="form.maxUses" :min="1" :max="1000" :disabled="!!tokenResult" />
          </el-form-item>
          <el-form-item label="Agent 接入地址" :error="fieldErrors.agentServerAddr">
            <el-input
              v-model="form.agentServerAddr"
              placeholder="caiji-01:8443"
              :disabled="!!tokenResult"
            />
          </el-form-item>
          <el-form-item label="控制台地址" :error="fieldErrors.consoleUrl">
            <el-input v-model="form.consoleUrl" placeholder="https://console.example.com" :disabled="!!tokenResult" />
          </el-form-item>
          <el-form-item label="控制台证书">
            <el-checkbox v-model="form.agentInsecure" :disabled="!!tokenResult">Linux 跳过校验</el-checkbox>
          </el-form-item>
          <template v-if="tokenResult">
            <el-form-item label="Linux">
              <el-input :model-value="tokenResult.installCommand ?? ''" type="textarea" :rows="3" readonly />
            </el-form-item>
            <el-form-item v-if="tokenResult.installCommandWindows" label="Windows">
              <el-input :model-value="tokenResult.installCommandWindows ?? ''" type="textarea" :rows="3" readonly />
            </el-form-item>
            <el-form-item label="有效期至">
              <div class="flex-c gap-2">
                <span>{{ formatTime(tokenResult.expiresAt ?? null) }}</span>
                <el-button link type="primary" @click="copyText(tokenResult.installCommand ?? '')">复制 Linux</el-button>
                <el-tooltip :disabled="!!tokenResult.installCommandWindows" content="Windows 安装需要 HTTPS 控制台地址">
                  <span>
                    <el-button
                      link
                      type="primary"
                      :disabled="!tokenResult.installCommandWindows"
                      @click="copyText(tokenResult.installCommandWindows ?? '')"
                    >复制 Windows</el-button>
                  </span>
                </el-tooltip>
              </div>
            </el-form-item>
          </template>
        </template>

        <template v-else>
          <el-form-item label="协议">
            <el-radio-group v-model="form.agentDeployMethod" :disabled="!!deployResult">
              <el-radio-button value="ssh">SSH</el-radio-button>
              <el-radio-button value="winrm">WinRM</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="采集节点" :error="fieldErrors.nodeId">
            <el-select v-model="form.nodeId" class="w-full" placeholder="选择节点" :disabled="!!deployResult">
              <el-option
                v-for="node in collectNodes"
                :key="node.id"
                :label="node.online ? node.name : `${node.name}（离线）`"
                :value="node.id"
                :disabled="!node.online"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="目标" :error="fieldErrors.targets">
            <el-input
              v-model="form.targetsText"
              type="textarea"
              :rows="4"
              placeholder="10.0.0.1, 10.0.0.0/24, web-01"
              :disabled="!!deployResult"
            />
          </el-form-item>
          <el-form-item label="凭据" :error="fieldErrors.credentialAlias">
            <div class="field-row">
              <el-select
                v-model="form.credentialAlias"
                class="field-grow"
                placeholder="选择凭据"
                :disabled="!!deployResult"
              >
                <el-option
                  v-for="credential in mainCredentialOptions"
                  :key="credential.alias"
                  :label="credential.alias"
                  :value="credential.alias"
                  :disabled="credentialDisabled(credential)"
                  :title="credentialDisabledTitle(credential)"
                />
              </el-select>
              <el-button
                :disabled="!form.nodeId || !!deployResult"
                :title="form.nodeId ? '' : '请先选择采集节点'"
                @click="openCredential"
              >
                录入凭据
              </el-button>
            </div>
          </el-form-item>
          <el-form-item
            v-if="form.agentDeployMethod === 'ssh'"
            label="跳板机"
            :error="fieldErrors.jumpHosts"
          >
            <div class="jump-list">
              <div v-for="(jump, index) in form.jumpHosts" :key="index" class="jump-row">
                <el-input v-model="jump.address" placeholder="host:port" :disabled="!!deployResult" />
                <el-select
                  v-model="jump.credentialAlias"
                  class="jump-credential"
                  placeholder="凭据"
                  :disabled="!!deployResult"
                >
                  <el-option
                    v-for="credential in jumpCredentialOptions"
                    :key="credential.alias"
                    :label="credential.alias"
                    :value="credential.alias"
                    :disabled="credentialDisabled(credential)"
                    :title="credentialDisabledTitle(credential)"
                  />
                </el-select>
                <el-button
                  link
                  type="danger"
                  title="移除"
                  aria-label="移除跳板机"
                  :disabled="!!deployResult"
                  @click="removeJump(index)"
                >
                  <el-icon><IconDelete /></el-icon>
                </el-button>
              </div>
              <el-button
                :disabled="form.jumpHosts.length >= 8 || !!deployResult"
                @click="addJump"
              >
                添加跳板机
              </el-button>
            </div>
          </el-form-item>
          <el-form-item label="并发" :error="fieldErrors.concurrency">
            <el-input-number v-model="form.concurrency" :min="1" :max="200" :disabled="!!deployResult" />
          </el-form-item>
          <el-form-item label="回退无代理">
            <el-switch v-model="form.fallbackToAgentless" :disabled="!!deployResult" />
          </el-form-item>
          <div v-if="deployResult" class="result-panel">
            <el-button v-if="deployResult.deployTaskId" link type="primary"
              @click="emit('open-task', deployResult.deployTaskId)">查看安装任务</el-button>
            <el-button v-if="deployResult.agentlessTaskId" link type="primary"
              @click="emit('open-task', deployResult.agentlessTaskId)">查看回退任务</el-button>
            <div class="stat-row">
              <div class="stat">
                <b>{{ deployResult.supportedTargets?.length ?? 0 }}</b>
                <span>支持目标</span>
              </div>
              <div class="stat">
                <b>{{ deployResult.unsupportedSkippedCount ?? 0 }}</b>
                <span>不支持跳过</span>
              </div>
              <div class="stat">
                <b>{{ deployResult.agentlessFallbackCount ?? 0 }}</b>
                <span>无代理回退</span>
              </div>
              <div class="stat">
                <b>{{ deployResult.ebpfFallbackCount ?? 0 }}</b>
                <span>能力回退</span>
              </div>
            </div>
            <el-table
              v-if="deployResult.unsupportedSkipped?.length"
              :data="deployResult.unsupportedSkipped"
              size="small"
            >
              <el-table-column label="目标" min-width="140">
                <template #default="{ row }">{{ row.target || '—' }}</template>
              </el-table-column>
              <el-table-column label="系统" min-width="150">
                <template #default="{ row }">{{ osText(row) }}</template>
              </el-table-column>
              <el-table-column label="原因" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">{{ row.reason || '—' }}</template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </template>

      <!-- 云 API -->
      <template v-else>
        <el-form-item label="云厂商" :error="fieldErrors.provider">
          <el-select v-model="form.cloudProvider" class="w-full" placeholder="选择云厂商">
            <el-option
              v-for="item in CLOUD_PROVIDER_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="地域" :error="fieldErrors.regions">
          <el-select
            v-model="form.cloudRegions"
            class="w-full"
            multiple
            filterable
            :filter-method="filterRegions"
            :allow-create="allowCustomRegion"
            :reserve-keyword="false"
            default-first-option
            @visible-change="regionQuery = ''"
            placeholder="选择地域"
          >
            <template #label="{ value }">
              <span :title="String(value)">{{ cloudRegionLabel(form.cloudProvider, String(value)) }}</span>
            </template>
            <el-option
              v-for="region in regionOptions"
              :key="region.value"
              :label="region.label"
              :value="region.value"
              :title="region.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="采集节点" :error="fieldErrors.nodeId">
          <el-select v-model="form.nodeId" class="w-full" placeholder="选择节点">
            <el-option
              v-for="node in collectNodes"
              :key="node.id"
              :label="node.online ? node.name : `${node.name}（离线）`"
              :value="node.id"
              :disabled="!node.online"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="只读 AK" :error="fieldErrors.credentialAlias">
          <div class="field-row">
            <el-select v-model="form.credentialAlias" class="field-grow" placeholder="选择凭据">
              <el-option
                v-for="credential in mainCredentialOptions"
                :key="credential.alias"
                :label="credential.alias"
                :value="credential.alias"
              />
            </el-select>
            <el-button
              :disabled="!form.nodeId"
              :title="form.nodeId ? '' : '请先选择采集节点'"
              @click="openCredential"
            >
              录入凭据
            </el-button>
          </div>
        </el-form-item>
        <el-form-item label="性能周期" :error="fieldErrors.perfDays">
          <el-radio-group v-model="form.cloudPerfDays">
            <el-radio-button :value="7">7 天</el-radio-button>
            <el-radio-button :value="14">14 天</el-radio-button>
            <el-radio-button :value="30">30 天</el-radio-button>
          </el-radio-group>
        </el-form-item>
      </template>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">{{ isResultDone ? '完成' : '取消' }}</el-button>
      <el-button v-if="!isResultDone" type="primary" :loading="submitting" @click="submit">
        {{ submitLabel }}
      </el-button>
    </template>

    <CredentialDialog
      v-model="credentialVisible"
      :project-id="projectId"
      :node-id="form.nodeId"
      :method="credentialContext"
      :sampling="(isDirectMethod && form.samplingEnabled) || isAgentDeploy"
      @saved="onCredentialSaved"
    />
  </el-dialog>
</template>

<script setup lang="ts">
  import { computed, reactive, ref, watch } from 'vue'
  import dayjs from 'dayjs'
  import { ElMessage } from 'element-plus/es/components/message/index'
  import IconDelete from '~icons/ri/delete-bin-line'
  import type { NodeInfo } from '@/api/nodes'
  import { agentApi, type AgentDeployResult, type AgentInstallToken } from '@/api/agents'
  import {
    CLOUD_PROVIDER_OPTIONS,
    CLOUD_REGION_OPTIONS,
    cloudRegionLabel,
    matchesRegion,
    cloudSyncApi,
    type CloudProvider
  } from '@/api/cloudSync'
  import {
    credentialApi,
    type CredentialInfo,
    type CredentialMethod,
    type CredentialType
  } from '@/api/credentials'
  import {
    COLLECT_ITEM_OPTIONS,
    taskApi,
    type CollectTask,
    type CollectTaskCreateMethod,
    type CollectTaskPayload
  } from '@/api/collectTasks'
  import { extractFieldErrors } from '@/api/error'
  import CredentialDialog from './CredentialDialog.vue'

  type TaskFormMethod = CollectTaskCreateMethod | 'agent' | 'cloud_api'
  type AgentMode = 'command' | 'deploy'

  const props = defineProps<{
    modelValue: boolean
    projectId: string
    nodes: NodeInfo[]
    agentTarget?: { nodeId: string; target: string }
  }>()

  const emit = defineEmits<{
    (e: 'update:modelValue', value: boolean): void
    (e: 'created', task?: CollectTask): void
    (e: 'cloud-synced'): void
    (e: 'open-task', id: string): void
  }>()

  const visible = computed({
    get: () => props.modelValue,
    set: (value: boolean) => emit('update:modelValue', value)
  })

  interface JumpFormRow {
    address: string
    credentialAlias: string
  }

  const form = reactive({
    name: '',
    method: 'ssh' as TaskFormMethod,
    nodeId: '',
    targetsText: '',
    credentialAlias: '',
    jumpHosts: [] as JumpFormRow[],
    items: COLLECT_ITEM_OPTIONS.map((item) => item.value) as string[],
    samplingEnabled: false,
    perfDays: 14,
    concurrency: 50,
    agentMode: 'command' as AgentMode,
    agentDeployMethod: 'ssh' as CollectTaskCreateMethod,
    maxUses: 100,
    agentServerAddr: '',
    consoleUrl: '',
    agentInsecure: false,
    fallbackToAgentless: true,
    cloudProvider: 'aliyun' as CloudProvider,
    cloudRegions: [] as string[],
    cloudPerfDays: 14
  })
  const fieldErrors = ref<Record<string, string>>({})
  const submitting = ref(false)
  const credentials = ref<CredentialInfo[]>([])
  const credentialVisible = ref(false)
  const tokenResult = ref<AgentInstallToken | null>(null)
  const deployResult = ref<AgentDeployResult | null>(null)
  const defaultAgentServerAddr = ref('')

  const isDirectMethod = computed(() => form.method === 'ssh' || form.method === 'winrm')
  const isAgentDeploy = computed(() => form.method === 'agent' && form.agentMode === 'deploy')
  const isResultDone = computed(
    () =>
      (form.method === 'agent' &&
        form.agentMode === 'command' &&
        !!tokenResult.value) ||
      (form.method === 'agent' && form.agentMode === 'deploy' && !!deployResult.value)
  )
  const submitLabel = computed(() => {
    if (form.method === 'agent') return form.agentMode === 'command' ? '生成命令' : '开始下发'
    if (form.method === 'cloud_api') return '开始同步'
    return '创建'
  })

  const collectNodes = computed(() => props.nodes.filter((node) => node.mode === 'collect' && !node.revoked))
  const regionQuery = ref('')
  const regionOptions = computed(() => (CLOUD_REGION_OPTIONS[form.cloudProvider] ?? [])
    .filter(({ label, value }) => matchesRegion(label, value, regionQuery.value)))
  const allowCustomRegion = computed(() => form.cloudProvider !== 'ctyun' &&
    !regionOptions.value.length && /^[a-zA-Z0-9_-]+$/.test(regionQuery.value))

  function filterRegions(query: string) {
    regionQuery.value = query
  }

  const credentialContext = computed<CredentialMethod>(() => {
    if (form.method === 'cloud_api') return 'cloud_api'
    if (form.method === 'agent') return form.agentDeployMethod === 'winrm' ? 'winrm' : 'ssh'
    return form.method === 'winrm' ? 'winrm' : 'ssh'
  })

  function compatible(type: CredentialType, method: CredentialMethod): boolean {
    if (method === 'cloud_api') return type === 'cloud_ak_sk'
    if (method === 'winrm') return type === 'winrm_password'
    return type === 'ssh_password' || type === 'ssh_key'
  }

  const nodeCredentials = computed(() => credentials.value.filter((item) => item.nodeId === form.nodeId))
  const mainCredentialOptions = computed(() =>
    nodeCredentials.value.filter((item) => compatible(item.type, credentialContext.value))
  )
  const jumpCredentialOptions = computed(() =>
    nodeCredentials.value.filter((item) => item.type === 'ssh_password' || item.type === 'ssh_key')
  )

  async function loadCredentials() {
    if (!props.projectId) {
      credentials.value = []
      return
    }
    try {
      credentials.value = await credentialApi.list(props.projectId)
    } catch {
      credentials.value = []
    }
  }

  function agentAdvertiseAddr(nodeId: string): string {
    return props.nodes.find((node) => node.id === nodeId)?.agentAdvertiseAddr ?? ''
  }

  function prefillAgentServerAddr() {
    form.agentServerAddr = agentAdvertiseAddr(form.nodeId) || defaultAgentServerAddr.value || ''
  }

  async function loadAgentInstallInfo() {
    if (!props.projectId) return
    try {
      const info = await agentApi.installInfo(props.projectId)
      if (!form.consoleUrl) form.consoleUrl = info.consoleUrl || window.location.origin
      defaultAgentServerAddr.value = info.serverAddr ?? ''
      if (!form.agentServerAddr) {
        form.agentServerAddr = agentAdvertiseAddr(form.nodeId) || defaultAgentServerAddr.value
      }
      form.agentInsecure = info.insecure ?? false
    } catch {
      if (!form.consoleUrl) form.consoleUrl = window.location.origin
    }
  }

  function resetForm() {
    form.name = ''
    form.method = 'ssh'
    form.nodeId = ''
    form.targetsText = ''
    form.credentialAlias = ''
    form.jumpHosts = []
    form.items = COLLECT_ITEM_OPTIONS.map((item) => item.value)
    form.samplingEnabled = false
    form.perfDays = 14
    form.concurrency = 50
    form.agentMode = 'command'
    form.agentDeployMethod = 'ssh'
    form.maxUses = 100
    form.agentServerAddr = ''
    form.consoleUrl = ''
    form.agentInsecure = false
    defaultAgentServerAddr.value = ''
    form.fallbackToAgentless = true
    form.cloudProvider = 'aliyun'
    form.cloudRegions = []
    regionQuery.value = ''
    form.cloudPerfDays = 14
    fieldErrors.value = {}
    credentialVisible.value = false
    tokenResult.value = null
    deployResult.value = null
  }

  function onClosed() {
    credentialVisible.value = false
    tokenResult.value = null
    deployResult.value = null
  }

  watch(
    () => props.modelValue,
    (open) => {
      if (!open) {
        credentialVisible.value = false
        tokenResult.value = null
        deployResult.value = null
        return
      }
      resetForm()
      if (props.agentTarget) {
        form.method = 'agent'
        form.nodeId = props.agentTarget.nodeId
        form.targetsText = props.agentTarget.target
        form.agentDeployMethod = 'winrm'
        form.maxUses = 1
      }
      void loadCredentials()
      void loadAgentInstallInfo()
    },
    { immediate: true }
  )

  watch(
    () => form.nodeId,
    () => {
      if (!mainCredentialOptions.value.some((item) => item.alias === form.credentialAlias)) {
        form.credentialAlias = ''
      }
      for (const jump of form.jumpHosts) jump.credentialAlias = ''
      if (form.method === 'agent' && form.agentMode === 'command') prefillAgentServerAddr()
    }
  )

  watch(
    () => form.method,
    (method) => {
      fieldErrors.value = {}
      tokenResult.value = null
      deployResult.value = null
      if (method === 'winrm') form.jumpHosts = []
      if (method === 'agent' && form.agentDeployMethod === 'winrm') form.jumpHosts = []
      if (method === 'agent' && form.agentMode === 'command' && !form.agentServerAddr) prefillAgentServerAddr()
      if (!mainCredentialOptions.value.some((item) => item.alias === form.credentialAlias)) {
        form.credentialAlias = ''
      }
    }
  )

  watch(
    () => form.agentMode,
    () => {
      fieldErrors.value = {}
      tokenResult.value = null
      deployResult.value = null
      if (form.agentMode === 'command' && !form.agentServerAddr) prefillAgentServerAddr()
      const selected = selectedCredential(form.credentialAlias)
      if (selected && credentialDisabled(selected)) form.credentialAlias = ''
    }
  )

  watch(
    () => form.agentDeployMethod,
    (method) => {
      if (method === 'winrm') form.jumpHosts = []
      if (!mainCredentialOptions.value.some((item) => item.alias === form.credentialAlias)) {
        form.credentialAlias = ''
      }
    }
  )

  watch(
    () => form.cloudProvider,
    () => {
      regionQuery.value = ''
      form.cloudRegions = []
    }
  )

  function credentialDisabled(credential: CredentialInfo): boolean {
    if (isDirectMethod.value && form.samplingEnabled && credential.autoDelete) return true
    return isAgentDeploy.value && credential.autoDelete
  }

  function credentialDisabledTitle(credential: CredentialInfo): string {
    if (!credentialDisabled(credential)) return ''
    if (isDirectMethod.value && form.samplingEnabled) return '持续采样需使用保留凭据'
    return 'Agent 批量下发需使用保留凭据'
  }

  watch(
    () => form.samplingEnabled,
    () => {
      fieldErrors.value = {}
      form.credentialAlias = ''
      for (const jump of form.jumpHosts) jump.credentialAlias = ''
    }
  )

  function selectedCredential(alias: string): CredentialInfo | undefined {
    return credentials.value.find((item) => item.alias === alias)
  }

  function addJump() {
    if (form.jumpHosts.length >= 8) return
    form.jumpHosts.push({ address: '', credentialAlias: '' })
  }

  function removeJump(index: number) {
    form.jumpHosts.splice(index, 1)
  }

  function openCredential() {
    if (!form.nodeId) return
    credentialVisible.value = true
  }

  async function onCredentialSaved(saved: CredentialInfo) {
    await loadCredentials()
    if (saved.nodeId === form.nodeId && compatible(saved.type, credentialContext.value)) {
      form.credentialAlias = saved.alias
    }
  }

  function parseTargets(text: string): string[] {
    return text
      .split(/[\s,，;；]+/)
      .map((item) => item.trim())
      .filter(Boolean)
  }

  function validate(): Record<string, string> {
    const errors: Record<string, string> = {}
    if (isDirectMethod.value) {
      if (!form.name.trim()) errors.name = '请填写任务名称'
      if (!form.nodeId) errors.nodeId = '请选择采集节点'
      const targets = parseTargets(form.targetsText)
      if (!targets.length) errors.targets = '请填写目标'
      else if (targets.length > 500) errors.targets = '最多 500 个目标'
      if (!form.credentialAlias) errors.credentialAlias = '请选择凭据'
      if (form.method === 'ssh') {
        if (form.jumpHosts.length > 8) errors.jumpHosts = '最多 8 级跳板机'
        else if (form.jumpHosts.some((jump) => !jump.address.trim() || !jump.credentialAlias)) {
          errors.jumpHosts = '请填写跳板机地址与凭据'
        }
      }
      if (!form.items.length) errors.items = '请选择采集项'
      if (form.samplingEnabled) {
        if (![7, 14, 30].includes(form.perfDays)) errors.perfDays = '请选择性能周期'
        const main = selectedCredential(form.credentialAlias)
        if (main?.autoDelete) errors.credentialAlias = '持续采样需使用保留凭据'
        if (form.jumpHosts.some((jump) => selectedCredential(jump.credentialAlias)?.autoDelete)) {
          errors.jumpHosts = '持续采样需使用保留凭据'
        }
      }
      if (!form.concurrency || form.concurrency < 1 || form.concurrency > 200) {
        errors.concurrency = '并发范围为 1 ~ 200'
      }
      return errors
    }
    if (form.method === 'agent' && form.agentMode === 'command') {
      if (!form.maxUses || form.maxUses < 1 || form.maxUses > 1000) errors.maxUses = '范围为 1 ~ 1000'
      if (!form.consoleUrl.trim()) errors.consoleUrl = '请填写控制台地址'
      if (!form.agentServerAddr.trim()) errors.agentServerAddr = '请填写 Agent 接入地址'
      return errors
    }
    if (form.method === 'agent') {
      if (!form.nodeId) errors.nodeId = '请选择采集节点'
      const targets = parseTargets(form.targetsText)
      if (!targets.length) errors.targets = '请填写目标'
      else if (targets.length > 500) errors.targets = '最多 500 个目标'
      if (!form.credentialAlias) errors.credentialAlias = '请选择凭据'
      else if (selectedCredential(form.credentialAlias)?.autoDelete) {
        errors.credentialAlias = 'Agent 批量下发需使用保留凭据'
      }
      if (form.agentDeployMethod === 'ssh') {
        if (form.jumpHosts.length > 8) errors.jumpHosts = '最多 8 级跳板机'
        else if (form.jumpHosts.some((jump) => !jump.address.trim() || !jump.credentialAlias)) {
          errors.jumpHosts = '请填写跳板机地址与凭据'
        }
        if (form.jumpHosts.some((jump) => selectedCredential(jump.credentialAlias)?.autoDelete)) {
          errors.jumpHosts = 'Agent 批量下发需使用保留凭据'
        }
      }
      if (!form.concurrency || form.concurrency < 1 || form.concurrency > 200) {
        errors.concurrency = '并发范围为 1 ~ 200'
      }
      return errors
    }
    if (!form.cloudProvider) errors.provider = '请选择云厂商'
    if (!form.cloudRegions.length) errors.regions = '请选择地域'
    else if (form.cloudProvider === 'ctyun' && form.cloudRegions.some(code =>
      !CLOUD_REGION_OPTIONS.ctyun.some(option => option.value === code))) {
      errors.regions = '请选择长沙42资源池'
    }
    if (!form.nodeId) errors.nodeId = '请选择采集节点'
    if (!form.credentialAlias) errors.credentialAlias = '请选择凭据'
    if (![7, 14, 30].includes(form.cloudPerfDays)) errors.perfDays = '请选择性能周期'
    return errors
  }

  async function submit() {
    if (submitting.value || !props.projectId || isResultDone.value) return
    const errors = validate()
    fieldErrors.value = errors
    if (Object.keys(errors).length) return

    submitting.value = true
    try {
      if (isDirectMethod.value) {
        const payload: CollectTaskPayload = {
          name: form.name.trim(),
          nodeId: form.nodeId,
          method: form.method as CollectTaskCreateMethod,
          targets: parseTargets(form.targetsText),
          credentialAlias: form.credentialAlias,
          jumpHosts:
            form.method === 'ssh'
              ? form.jumpHosts.map((jump) => ({
                  address: jump.address.trim(),
                  credentialAlias: jump.credentialAlias
                }))
              : [],
          items: [...form.items],
          samplingEnabled: form.samplingEnabled,
          ...(form.samplingEnabled ? { perfDays: form.perfDays } : {}),
          concurrency: form.concurrency
        }
        const created = await taskApi.create(props.projectId, payload)
        ElMessage.success('任务已创建')
        visible.value = false
        emit('created', created)
      } else if (form.method === 'agent' && form.agentMode === 'command') {
        const consoleUrl = form.consoleUrl.trim()
        tokenResult.value = await agentApi.createInstallToken(props.projectId, {
          ...(form.nodeId ? { nodeId: form.nodeId } : {}),
          maxUses: form.maxUses,
          serverAddr: form.agentServerAddr.trim(),
          consoleUrl,
          insecure: form.agentInsecure
        })
        ElMessage.success('安装命令已生成')
      } else if (form.method === 'agent') {
        deployResult.value = await agentApi.deploy(props.projectId, {
          nodeId: form.nodeId,
          method: form.agentDeployMethod,
          targets: parseTargets(form.targetsText),
          credentialAlias: form.credentialAlias,
          jumpHosts:
            form.agentDeployMethod === 'ssh'
              ? form.jumpHosts.map((jump) => ({
                  address: jump.address.trim(),
                  credentialAlias: jump.credentialAlias
                }))
              : [],
          concurrency: form.concurrency,
          fallbackToAgentless: form.fallbackToAgentless
        })
        ElMessage.success('Agent 下发已创建')
        emit('created')
      } else {
        await cloudSyncApi.trigger(props.projectId, {
          nodeId: form.nodeId,
          provider: form.cloudProvider,
          regions: [...form.cloudRegions],
          credentialAlias: form.credentialAlias,
          perfDays: form.cloudPerfDays
        })
        ElMessage.success('云 API 同步已创建')
        visible.value = false
        emit('cloud-synced')
      }
    } catch (error) {
      fieldErrors.value = extractFieldErrors(error)
      ElMessage.error(error instanceof Error ? error.message : '操作失败')
    } finally {
      submitting.value = false
    }
  }

  async function copyText(text: string) {
    if (!text) return
    if (!navigator.clipboard) {
      ElMessage.error('复制失败')
      return
    }
    try {
      await navigator.clipboard.writeText(text)
      ElMessage.success('已复制')
    } catch {
      ElMessage.error('复制失败')
    }
  }

  function osText(row: { osName?: string; osVersion?: string }): string {
    const text = [row.osName, row.osVersion].filter(Boolean).join(' ')
    return text || '—'
  }

  function formatTime(value: string | null): string {
    if (!value) return '—'
    const date = dayjs(value)
    return date.isValid() ? date.format('YYYY-MM-DD HH:mm:ss') : value
  }
</script>

<style scoped lang="scss">
  .field-row {
    display: flex;
    gap: 8px;
    align-items: center;
    width: 100%;
  }

  .field-grow {
    flex: 1;
  }

  .jump-list {
    width: 100%;
  }

  .jump-row {
    display: flex;
    gap: 8px;
    align-items: center;
    margin-bottom: 8px;

    .el-input {
      flex: 1;
    }
  }

  .jump-credential {
    width: 160px;
  }

  .result-panel {
    margin-bottom: 12px;
  }

  .stat-row {
    display: grid;
    grid-template-columns: repeat(4, 1fr);
    gap: 8px;
    margin-bottom: 12px;
  }

  .stat {
    display: flex;
    flex-direction: column;
    gap: 2px;
    padding: 10px 12px;
    background: var(--art-gray-100);
    border-radius: var(--radius-card-xs);

    b {
      font-size: 18px;
      font-weight: 600;
      color: var(--art-gray-900);
    }

    span {
      font-size: 12px;
      color: var(--art-gray-600);
    }
  }
</style>
