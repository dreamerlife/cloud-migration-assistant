<!-- 使用说明 · @spec QDS-FE v1.1.0 -->
<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card">
      <div class="flex-cb mb-3">
        <h3 class="m-0 text-base font-600">使用说明</h3>
      </div>
      <div class="help-body">
        <section id="node-register">
          <h4>采集节点接入</h4>
          <ol>
            <li>
              在「采集任务 → 采集节点」点击「生成注册命令」，填写节点名称与节点接入地址，复制生成的命令到客户服务器执行。命令会从控制台下载与当前控制台同版本的
              <code>cma-node</code>（Linux amd64 / arm64），校验 SHA-256 后安装到 <code>/usr/local/bin</code>，完成注册并安装、启动
              <code>cma-node.service</code> systemd 服务；需要 <code>curl</code> 与 <code>sudo</code>（或 root）。
            </li>
            <li>注册令牌只显示一次，24 小时内单次有效。</li>
            <li>
              节点接入地址为节点可访问的控制台 gRPC 地址；控制台未配置时需手工填写，配置项为
              <code>cma.node-gateway.public-grpc-address</code>（环境变量 <code>CMA_NODE_PUBLIC_GRPC_ADDR</code>）。
            </li>
            <li>
              控制台使用自签证书时勾选「跳过校验」，命令会跳过控制台证书校验（仅限私有化自签证书场景）。
            </li>
            <li>
              注册成功后自动作为 systemd 服务 <code>cma-node.service</code> 运行，无需保持终端；日志用
              <code>journalctl -u cma-node -f</code> 查看。无 systemd 的环境按输出提示手动启动
              <code>cma-node --mode collect --config /etc/cma/node.yaml</code>（迁移节点为 <code>--mode migrate</code>）。
            </li>
            <li>节点上线后列表通过实时推送在 5 秒内自动刷新；90 秒内未收到心跳判定为离线。</li>
            <li>注销节点后其证书立即失效、连接断开，需重新生成注册命令接入。</li>
          </ol>
        </section>
      </div>
    </el-card>
  </div>
</template>

<style scoped lang="scss">
  .help-body {
    max-width: 720px;
    line-height: 1.7;
    color: var(--art-gray-700);

    h4 {
      margin: 0 0 8px;
      font-size: 15px;
      font-weight: 500;
      color: var(--art-gray-900);
    }

    ol {
      margin: 0;
      padding-left: 20px;
    }

    code {
      padding: 2px 4px;
      font-size: 12px;
      color: var(--art-gray-800);
      background: var(--art-gray-100);
      border-radius: 4px;
    }
  }
</style>
