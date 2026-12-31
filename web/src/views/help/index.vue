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
            <li>
              「Agent 接入地址」留空时，采集节点自动探测本机出站 IPv4 并使用端口 8443。多网卡、跨网或地址映射时请填写目标主机可达的
              <code>主机:端口</code>。批量下发与一键安装共用此地址。自动探测失败时，在注册命令中补充 <code>--agent-advertise-addr</code> 和地址后重试。
            </li>
            <li>注册令牌只显示一次，24 小时内单次有效。</li>
            <li>
              节点接入地址为节点可访问的控制台 gRPC 地址；控制台未配置时需手工填写，配置项为
              <code>cma.node-gateway.public-grpc-address</code>（环境变量 <code>CMA_NODE_PUBLIC_GRPC_ADDR</code>）。
            </li>
            <li>
              注册时自动签发节点证书：节点在本机生成密钥与 CSR，控制台内置 CA 签发有效期 1 年的节点证书（到期前 30 天自动续签），并写入
              <code>/var/lib/cma/node.crt</code>、<code>node.key</code>、<code>ca.crt</code> 与 <code>/etc/cma/node.yaml</code>，无需手工复制证书。
            </li>
            <li>
              控制台使用自签证书时，节点安装注册与 Linux Agent 批量下载可分别选择跳过校验。两项默认关闭，均不影响 Agent 上报时的证书校验。
            </li>
            <li>
              首次通过 SSH 采集或批量下发前，请向主机管理员核实目标和各级跳板机的 SHA256 指纹。在采集节点逐台执行
              <pre><code>sudo cma-node trust-ssh --host 10.0.0.9:22 --fingerprint 'SHA256:…'</code></pre>
              无法直连时追加 <code>--public-key /path/host.pub</code>，使用管理员提供的主机公钥。确认后重试任务即可。指纹变更时先核实原因，已有记录不会被自动覆盖。
            </li>
            <li>
              注册成功后自动作为 systemd 服务 <code>cma-node.service</code> 运行，无需保持终端；日志用
              <code>journalctl -u cma-node -f</code> 查看。无 systemd 的环境按输出提示手动启动
              <code>cma-node --mode collect --config /etc/cma/node.yaml</code>（迁移节点为 <code>--mode migrate</code>）。
            </li>
            <li>节点上线后列表通过实时推送在 5 秒内自动刷新；90 秒内未收到心跳判定为离线。</li>
            <li>
              升级时若提示新旧地址冲突，请核实并仅保留 <code>agent_advertise_addr</code>。后续修改 Agent 接入地址：编辑该节点的 <code>/etc/cma/node.yaml</code> 中的 <code>agent_advertise_addr</code>（或为 <code>cma-node</code>
              服务配置环境变量 <code>CMA_NODE_AGENT_ADVERTISE_ADDR</code>，配置文件优先），然后重启 <code>cma-node</code>。留空时会重新探测。关闭监听或探测失败时，控制台保留上次上报的地址。
            </li>
            <li>注销节点后其证书立即失效、连接断开，需重新生成注册命令接入。</li>
          </ol>
        </section>

        <section id="node-upgrade">
          <h4>更新采集节点程序</h4>
          <p>
            <code>cma-node</code> 不会自动升级。控制台发布新版本后（新版节点程序随控制台提供），需要在每个采集节点手工替换程序并重启；控制台先完成部署，再逐台升级节点，旧节点仍可连接。
          </p>
          <ol>
            <li>选择没有采集或采样任务的时间窗执行；重启会中断该节点正在执行的采集任务，已持久化的采样作业在重启后恢复。</li>
            <li>
              下载当前控制台对应的节点程序与校验和，并校验 SHA-256（自签控制台给 <code>curl</code> 加 <code>-k</code> 或使用 <code>--cacert</code> 指定 CA；无
              <code>sha256sum</code> 时用 <code>shasum -a 256 -c</code>）：
              <pre><code>arch=$(uname -m); [ "$arch" = "x86_64" ] &amp;&amp; arch=amd64; [ "$arch" = "aarch64" ] &amp;&amp; arch=arm64
curl -fsSL https://&lt;控制台地址&gt;/api/v1/public/nodes/bin/cma-node-linux-$arch -o /tmp/cma-node.new
curl -fsSL https://&lt;控制台地址&gt;/api/v1/public/nodes/bin/cma-node-linux-$arch.sha256 -o /tmp/cma-node.sha256
echo "$(awk '{print $1}' /tmp/cma-node.sha256)  /tmp/cma-node.new" | sha256sum -c -</code></pre>
            </li>
            <li>
              替换程序并重启服务（<code>/etc/cma/node.yaml</code>、证书与 <code>/var/lib/cma</code> 数据均保留，无需重新注册）：
              <pre><code>sudo cp -p /usr/local/bin/cma-node /usr/local/bin/cma-node.bak
sudo systemctl stop cma-node
sudo install -m 0755 /tmp/cma-node.new /usr/local/bin/cma-node
sudo systemctl start cma-node
systemctl status cma-node --no-pager
journalctl -u cma-node -n 100 --no-pager</code></pre>
            </li>
            <li>
              在控制台确认该节点重新上线、最后心跳刷新。需要回滚时停止服务，恢复 <code>cma-node.bak</code> 后重新启动。安装路径或服务单元为自定义配置时，以
              <code>systemctl cat cma-node</code> 中的启动命令为准。
            </li>
          </ol>
          <ul>
            <li><strong>不要用旧的注册命令升级</strong>：注册令牌一次性且安装脚本会重新执行注册，升级只需替换 <code>cma-node</code> 程序并重启。</li>
            <li>节点列表显示的版本取自节点程序中的编译版本号；如升级后版本号未变化，以校验和或新功能表现判断是否替换成功。</li>
            <li>目标主机上的 <code>cma-agent</code> 是独立程序，升级 <code>cma-node</code> 不会更新已安装的 Agent；Agent 升级需重新生成安装令牌并重新安装。</li>
          </ul>
        </section>

        <section id="agent-install">
          <h4>Windows 安装 Agent 与证书要求</h4>
          <p>
            Windows Agent 的「一键安装命令」（管理员 PowerShell）与「批量下发」中的 WinRM 安装都会通过 HTTPS 下载安装脚本与程序，强制使用 TLS 1.2，并校验安装脚本、CA 的响应头摘要与 EXE 的 SHA-256。
            Windows <strong>不支持跳过 TLS 校验</strong>，安装命令不会携带跳过证书校验的参数；目标机必须信任控制台 HTTPS 证书，否则下载会失败。
          </p>
          <ol>
            <li>
              控制台使用自签证书或私有 CA 时，先在目标 Windows 上以管理员身份把控制台 HTTPS 证书（或其根 CA）加入本机受信任的根证书颁发机构：
              <pre><code>certutil -addstore -f Root C:\certs\console-tls.crt</code></pre>
              也可在管理员 PowerShell 执行 <code>Import-Certificate -FilePath C:\certs\console-tls.crt -CertStoreLocation Cert:\LocalMachine\Root</code>。这里导入的是控制台 Web 访问证书（部署目录的 <code>certs/tls.crt</code> 或其根 CA），不是 Agent 接入节点 8443 使用的 <code>ca.crt</code>。
            </li>
            <li>信任证书后再执行 Windows 一键安装命令，或在「新建采集任务 → Agent → 批量下发」选择 WinRM 下发；两者使用相同的证书校验要求。</li>
            <li>
              批量下发使用采集节点注册时保存的控制台 Web 地址。请确保 Windows 主机可以访问该 HTTPS 地址并信任证书。
            </li>
            <li>使用已有 Agent 的目标机升级/重装时同样需要目标机信任控制台 HTTPS 证书；重装需在控制台重新生成安装令牌。</li>
          </ol>
        </section>
      </div>
    </el-card>
  </div>
</template>

<style scoped lang="scss">
  .help-body {
    max-width: 820px;
    line-height: 1.7;
    color: var(--art-gray-700);

    section + section {
      margin-top: 28px;
    }

    h4 {
      margin: 0 0 8px;
      font-size: 15px;
      font-weight: 500;
      color: var(--art-gray-900);
    }

    p {
      margin: 0 0 8px;
    }

    ol,
    ul {
      margin: 0 0 8px;
      padding-left: 20px;
    }

    code {
      padding: 2px 4px;
      font-size: 12px;
      color: var(--art-gray-800);
      background: var(--art-gray-100);
      border-radius: 4px;
    }

    pre {
      margin: 8px 0 4px;
      padding: 10px 12px;
      overflow-x: auto;
      font-size: 12px;
      line-height: 1.6;
      color: var(--art-gray-800);
      background: var(--art-gray-100);
      border-radius: 6px;

      code {
        padding: 0;
        background: transparent;
      }
    }
  }
</style>