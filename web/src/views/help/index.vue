<template>
  <div class="art-full-height">
    <el-card shadow="never" class="art-table-card help">
      <aside>
        <h3 class="m-0 text-base font-600">使用说明</h3>
        <nav aria-label="使用说明目录">
          <div v-for="group in groups" :key="group.title">
            <h4>{{ group.title }}</h4>
            <router-link
              v-for="item in group.items"
              :key="item.id"
              :to="'#' + item.id"
              :class="{ selected: item === topic }"
              :aria-current-value="item === topic ? 'location' : 'false'"
            >{{ item.title }}</router-link>
          </div>
        </nav>
        <el-select class="compact" aria-label="选择章节" :model-value="topic.id" @change="selectTopic">
          <el-option-group v-for="group in groups" :key="group.title" :label="group.title">
            <el-option v-for="item in group.items" :key="item.id" :value="item.id" :label="item.title" />
          </el-option-group>
        </el-select>
      </aside>

      <article :id="topic.id" :key="topic.id" ref="article" tabindex="-1" aria-labelledby="topic-title">
        <header>
          <h2 id="topic-title">{{ topic.title }}</h2>
          <router-link v-if="entry" class="open-page" :to="{ name: entry.name }">
            打开{{ entry.meta?.title }}<el-icon><IconOpen /></el-icon>
          </router-link>
        </header>

        <template v-if="topic.id === 'start'">
          <ol>
            <li>
              <strong>进入要采集的项目</strong>
              在「项目列表」点击「进入」，核对顶部的项目名称和角色。新建任务、录入凭据和导入清单都需要交付工程师角色。
              <router-link to="#project">创建项目或邀请成员</router-link>
            </li>
            <li>
              <strong>按手头的数据选择一种方式</strong>
              在线采集先<router-link to="#node-register">接入采集节点</router-link>。已有在线节点可直接复用，只有表格时直接导入。
              <div class="choices">
                <router-link v-for="choice in choices" :key="choice.id" :to="'#' + choice.id">
                  <b>{{ choice.name }}</b>
                  <span>{{ choice.use }}</span>
                  <el-icon><IconArrow /></el-icon>
                </router-link>
              </div>
            </li>
            <li>
              <strong>核对结果，再扩大范围</strong>
              首次采集建议先选一台主机或一个地域。查看<router-link to="#tasks">任务进度和失败原因</router-link>，
              再到<router-link to="#inventory">资源清单</router-link>核对来源、更新时间和关键字段。导入的清单在确认合并后生效。
            </li>
          </ol>
        </template>

        <template v-else-if="topic.id === 'account'">
          <ol>
            <li>
              <strong>平台管理员开通租户</strong>
              在「租户管理 → 创建租户」填写租户名称、管理员姓名和邮箱。已有租户缺少管理员时，点击「设置管理员」，新建账号或选择已有服务方账号。
            </li>
            <li>
              <strong>租户管理员开通服务方账号</strong>
              在「账号管理 → 开通服务方账号」填写姓名和邮箱。客户由项目经理从<router-link to="#project">项目成员</router-link>中邀请。
            </li>
            <li>
              <strong>收件人激活并登录</strong>
              打开激活链接，设置并确认密码，点击「设置密码并登录」。以后用邮箱和密码登录，同一邮箱属于多个租户时还需填写租户标识。
            </li>
          </ol>
          <details>
            <summary>没有收到激活邮件</summary>
            <p>显示「邮件未发送」时，管理员可从结果窗口复制租户标识和激活链接，通过安全渠道仅发给本人。待激活的账号可在相应管理列表点击「重发激活」。</p>
          </details>
          <footer>登录后 <router-link to="#project">进入项目并确认角色 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'project'">
          <ol>
            <li>
              <strong>选择或创建项目</strong>
              在「项目列表」找到客户对应的项目，点击「进入」。已激活的服务方账号可点击「新建项目」，填写项目名称、客户名称、目标云和起止日期后点击「创建」。创建人自动成为项目经理。
            </li>
            <li>
              <strong>项目经理邀请成员</strong>
              进入「项目设置 → 成员 → 邀请成员」，输入邮箱、选择角色后点击「邀请」。服务方成员需先<router-link to="#account">开通并激活账号</router-link>，再接受项目角色分配。首次邀请的客户通过设置密码链接激活。
            </li>
            <li>
              <strong>分配角色并核对权限</strong>
              服务方可兼任多个角色，客户角色单独选择。项目经理本人也要采集时，在自己的成员行保留「项目经理」，加选「交付工程师」并点击「保存」。更换负责人时，先确保项目保留至少一名项目经理。
            </li>
          </ol>
          <details>
            <summary>找不到菜单，或按钮不可用</summary>
            <p>检查顶部项目选择器和「已归档」状态，再到「项目设置 → 权限矩阵」查看标有「当前」的角色。未加入项目时联系项目经理邀请。客户只能查看已定版的资源数据。</p>
          </details>
          <footer>项目准备好后 <router-link to="#start">选择采集或导入方式 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'network'">
          <NetworkDiagram />
          <p>
            采集节点主动与云迁移助手平台建立长连接。平台通过这条连接下发任务、接收结果，无需主动访问采集节点或目标主机。
            Agent 主动连接采集节点，目标主机无需为 Agent 开放入向端口。
          </p>
          <ol>
            <li>
              <strong>网络访问控制清单</strong>
              在接收端的安全组和防火墙中，仅允许对应的源 IP 或网段访问下表中的 TCP 端口。若发起端限制出站，也需放行到该目的地址和端口的连接。
              <div class="table-wrap">
                <table class="net-table" aria-label="网络访问控制清单">
                  <thead>
                    <tr>
                      <th v-for="column in networkColumns" :key="column" scope="col">{{ column }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="rule in networkRules" :key="rule[3]">
                      <td v-for="(value, i) in rule" :key="networkColumns[i]" :data-label="networkColumns[i]">{{ value }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <p>端口以实际部署为准。若负载均衡在 443 端口接收节点的 gRPC 连接并转发到平台 9090，采集节点无需直连 9090。</p>
            </li>
            <li>
              <strong>按采集方式放行</strong>
              在线采集先放通采集节点到平台的注册和长连接端口，再按实际方式配置。仅导入 Excel 时无需接入采集节点。
              <dl>
                <dt>云 API 同步</dt>
                <dd>采集节点访问云厂商 API，无需连接目标主机。</dd>
                <dt>无代理采集</dt>
                <dd>Linux 开放 SSH，Windows 按已启用的 WinRM 端口放行，来源限定为采集节点。</dd>
                <dt>手动安装 Agent</dt>
                <dd>目标主机访问平台下载程序，再连接采集节点。无需为安装开放 SSH 或 WinRM。</dd>
                <dt>批量安装 Agent</dt>
                <dd>在手动安装所需连接的基础上，允许采集节点通过 SSH 或 WinRM 访问目标主机。</dd>
                <dt>Agent 日常运行</dt>
                <dd>仅需目标主机访问采集节点的 Agent 接入端口（默认 8443）。无需继续远程采集时，可收回为安装临时放行的规则。</dd>
              </dl>
            </li>
          </ol>
          <h3>常见问题</h3>
          <details>
            <summary>跨网、使用 NAT 或跳板机时，来源地址填什么？</summary>
            <p>以接收端实际看到的源 IP 或网段为准。经过 NAT 时填写转换后的地址。采集节点的 8443 仅允许 Agent 所在主机或其出口地址访问。不要将管理端口向整个公网开放。</p>
            <p>SSH 经跳板机时逐跳放行，目标主机只允许最后一级跳板机访问。WinRM 由采集节点直接发起，不经过 SSH 跳板机。</p>
            <p>多网卡或端口映射环境下，「节点接入地址」填写采集节点能访问的平台地址，「Agent 接入地址」填写目标主机能访问的采集节点地址。</p>
          </details>
          <details>
            <summary>注册失败、节点离线或 Agent 无法上报，在哪里检查？</summary>
            <p>在采集节点检查平台 Web 和节点接入端口。无代理采集或批量安装时，再检查对应目标主机的 SSH 或 WinRM 端口。将示例域名和端口替换为实际值。</p>
            <pre><code>curl -I https://console.example.com
nc -vz gateway.example.com 9090
nc -vz linux.example.com 22
nc -vz windows.example.com 5985</code></pre>
            <p>目标主机安装时检查平台 HTTPS 和证书信任，上报时检查采集节点的 Agent 接入地址。Windows 在 PowerShell 中执行以下命令，Linux 可用 <code>nc -vz collector.example.com 8443</code>。</p>
            <pre><code>Test-NetConnection console.example.com -Port 443
Test-NetConnection collector.example.com -Port 8443</code></pre>
            <p>端口可达仅表示 TCP 连接成功。节点认证和 Agent 上报结果请分别核对节点心跳和主机数据更新时间。</p>
          </details>
          <details>
            <summary>平台内部端口需要对外开放吗？</summary>
            <p>无需对采集网络或公网开放。私有化部署中，若相关组件位于不同服务器，仅在对应组件间放行 Web 到控制台服务的 8080，以及控制台服务到 PostgreSQL 5432、Redis 6379 和 MinIO 9000 的内部连接。</p>
          </details>
          <footer>下一步 <router-link to="#node-register">接入采集节点 →</router-link> <router-link to="#agent-install">安装 Agent →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'node-register'">
          <ol>
            <li>
              <strong>选一台能访问目标资源的 Linux 服务器</strong>
              支持 amd64 和 arm64。准备 curl、sha256sum 或 shasum，以及 sudo 或 root 权限。服务器需能下载控制台程序并主动连接控制台的 gRPC 端口，端口和放通范围见<router-link to="#network">网络架构与端口</router-link>。
            </li>
            <li>
              <strong>在控制台生成注册命令</strong>
              打开「采集任务 → 采集节点 → 生成注册命令」，模式选「采集」，填写节点名称。核对下面两个方向的地址。
              <dl>
                <dt>节点接入地址</dt>
                <dd>采集节点连接的控制台 gRPC 地址。没有预填时，请向控制台管理员索取主机名和端口。</dd>
                <dt>Agent 接入地址</dt>
                <dd>目标主机连接的采集节点地址。留空自动探测出站 IPv4，默认端口 8443。多网卡、跨网或地址映射时，填写目标主机可访问的域名或 IP 和端口。</dd>
              </dl>
            </li>
            <li>
              <strong>在采集节点执行一次命令</strong>
              点击「复制命令」，在这台 Linux 服务器上执行。令牌仅显示一次，24 小时内单次有效。安装程序自动将节点配置写入 <code>/etc/cma/node.yaml</code>，将证书和私钥保存在 <code>/var/lib/cma</code>，并启动 systemd 服务。
            </li>
            <li>
              <strong>确认节点在线</strong>
              返回「采集节点」，核对名称、模式和「最后心跳」。状态为「在线」后再下发任务。终端打印的 Agent 接入地址应当能从目标主机访问。
            </li>
          </ol>
          <details>
            <summary>探测失败、注册后离线或使用私有证书</summary>
            <p>无法自动确定地址时，在原命令的安装参数中补上 <code>--agent-advertise-addr 主机:端口</code> 后重试。令牌已使用或过期时重新生成。</p>
            <p>检查控制台地址、代理、防火墙和服务日志。未安装 systemd 时按注册输出手动启动节点。</p>
            <pre><code>systemctl status cma-node --no-pager
sudo journalctl -u cma-node -n 100 --no-pager</code></pre>
            <p>优先让机器信任控制台 Web 证书。私有化自签环境下，节点安装注册与 Linux Agent 批量下载可分别选择跳过校验。两项默认关闭，均不影响 Agent 上报时的双向证书校验。</p>
          </details>
          <footer>节点在线后 <router-link to="#credentials">准备凭据与 SSH 指纹 →</router-link> <router-link to="#agent-install">直接生成 Agent 安装命令 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'credentials'">
          <ol>
            <li>
              <strong>选择实际执行任务的节点</strong>
              在「采集任务 → 管理凭据」选择在线采集节点和凭据类型，点击「新增凭据」。也可以在新建任务时选择节点，再点「录入凭据」。
            </li>
            <li>
              <strong>按连接方式填写并保存</strong>
              为凭据起一个便于识别的别名。SSH 使用用户名和密码或私钥，WinRM 使用用户名和密码，云 API 使用只读 AccessKey 和 SecretKey。
              持续采样和 Agent 批量下发需关闭「完成后删除」，跳板机凭据也要保留。
            </li>
            <li>
              <strong>使用 SSH 时，先核实主机指纹</strong>
              请主机管理员通过可信渠道提供 SHA256 主机指纹。在采集节点替换示例地址、端口和指纹，逐台确认目标和各级跳板机。
              <pre><code>sudo cma-node trust-ssh --host 10.0.0.9:22 --fingerprint 'SHA256:…'</code></pre>
              无法直连时，追加 <code>--public-key /path/host.pub</code> 并提供管理员交付的主机公钥。确认后下次连接生效，已失败的任务需重试，无需重启。
            </li>
          </ol>
          <details>
            <summary>指纹变更、权限不足或无法删除凭据</summary>
            <p>指纹不匹配时暂停连接，联系管理员查明主机是否重装或换钥。不要关闭校验。Linux 采集权限不足时，从「采集任务 → sudoers 片段」复制或下载所需权限，交给主机管理员审核。</p>
            <p>凭据按节点加密保存。检查别名所在节点和类型是否与任务一致。「使用中」的凭据无法删除，待任务和采样结束后再检查使用状态。</p>
          </details>
          <footer>选择方式 <router-link to="#direct">SSH / WinRM →</router-link> <router-link to="#agent-install">Agent 批量下发 →</router-link> <router-link to="#cloud">云 API →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'direct'">
          <ol>
            <li>
              <strong>选择协议和采集范围</strong>
              先完成<router-link to="#node-register">节点接入</router-link>与<router-link to="#credentials">凭据准备</router-link>。
              在「采集任务 → 新建采集任务」填写名称，Linux 选 SSH，Windows 选 WinRM。
            </li>
            <li>
              <strong>决定是否持续采样</strong>
              只需要当前配置时选「单次配置采集」。需要观察资源负载时选「配置及性能采集」，选择 7、14 或 30 天。采样从任务启动后累积，使用保留凭据。
            </li>
            <li>
              <strong>填写目标和连接路径</strong>
              选择在线节点，输入 IP、主机名或网段，用逗号或换行分隔。每个任务最多 500 个目标。选择匹配的凭据。经 SSH 跳转时，从采集节点出发按连接顺序「添加跳板机」，逐级填写地址和凭据，最多 8 级。
            </li>
            <li>
              <strong>选定采集项并创建</strong>
              勾选系统、资源、网络、软件等所需项目，按目标环境承载能力设置并发，点击「创建」。回到列表分别查看「状态」和「性能采样」。
            </li>
          </ol>
          <footer>创建后 <router-link to="#tasks">查看进度和处理失败主机 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'agent-install'">
          <ol>
            <li>
              <strong>从目标主机确认两个地址</strong>
              确认<router-link to="#node-register">采集节点在线</router-link>。目标主机需能从控制台 Web 地址下载程序，并连接 Agent 接入地址上报数据。批量下发默认沿用节点注册时保存的这两个地址。
            </li>
            <li>
              <strong>Windows 先确认 HTTPS 证书</strong>
              Windows 下载使用 TLS 1.2，必须信任控制台 Web 证书。一键安装和 WinRM 批量下发均不支持跳过校验。
              <details>
                <summary>使用私有 CA 或自签证书</summary>
                <p>先由管理员核实控制台 Web 根证书或自签证书，在目标 Windows 的管理员 PowerShell 中导入已核实的文件。请勿使用 Agent 上报端口的 ca.crt 代替。</p>
                <pre><code>certutil -addstore -f Root C:\certs\console-tls.crt</code></pre>
              </details>
            </li>
            <li>
              <strong>在「采集任务 → 新建采集任务 → Agent」任选一种安装方式</strong>
              <dl>
                <dt>一键安装命令</dt>
                <dd>由目标主机管理员执行。选择节点，核对预填的两个地址和最大使用次数，点击「生成命令」。按系统选择「复制 Linux」或「复制 Windows」，在有效期内使用相应管理员权限执行。命令含令牌，请妥善保管。Windows 请用管理员 PowerShell 执行。</dd>
                <dt>批量下发</dt>
                <dd>选择 SSH 或 WinRM、在线节点、目标和<router-link to="#credentials">保留凭据</router-link>。按需设置跳板机、并发和「回退无代理」，点击「开始下发」。查看安装任务，有回退时另查回退任务和跳过原因。</dd>
              </dl>
            </li>
            <li>
              <strong>确认收到上报</strong>
              在「资源清单 → 主机 → 详情」核对 Agent 状态和更新时间。下载完成或命令已生成时，还需等待主机实际安装并上报。
            </li>
          </ol>
          <footer>安装后 <router-link to="#inventory">核对主机和性能 →</router-link> <router-link to="#maintenance">停止或卸载 Agent →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'cloud'">
          <ol>
            <li>
              <strong>确认账号和地域</strong>
              在「采集任务 → 新建采集任务」选择「云 API」。选择云厂商，输入地域中文名称或编码搜索。天翼云仅提供长沙42资源池。其他厂商未列出的地域可输入原始编码。
            </li>
            <li>
              <strong>选择节点和只读 AK</strong>
              选择能访问云厂商接口的<router-link to="#node-register">在线节点</router-link>，在「只读 AK」选择对应的<router-link to="#credentials">云 API 凭据</router-link>。确认账号有权读取所选地域的资源和监控数据。
            </li>
            <li>
              <strong>选择历史性能周期，点击「开始同步」</strong>
              每次只同步一次。7、14 或 30 天表示本次请求的历史范围，实际返回取决于云厂商和指标可用性。需要更新数据时，从已成功的任务再次同步。
            </li>
            <li>
              <strong>按地域核对缺失项</strong>
              同步结束后查看「资源清单」的主机、云资源和对象存储。打开「采集任务 → 云 API 缺失项」，对照原因和补齐来源，按可用操作选择「主机内采集」或「导入补齐」。
            </li>
          </ol>
          <details>
            <summary>如何使用新凭据再次同步</summary>
            <p>在「采集任务」列表或详情中，对已完成且没有失败目标的云 API 任务点击「再次同步」。核对原厂商、全部地域、节点和性能周期。节点离线时先恢复连接。</p>
            <p>每次都要手动选择同一云账号的只读 AK，或点击「录入凭据」保存新凭据。启用「完成后删除」时，任务成功后清理本次凭据。点击「开始同步」创建新任务，原任务记录保留。「重试失败」仅处理失败目标。</p>
          </details>
          <footer>同步后 <router-link to="#inventory">核对云资源 →</router-link> <router-link to="#import">导入清单补齐 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'import'">
          <ol>
            <li>
              <strong>下载模板并准备清单</strong>
              在「资源清单 → 导入清单」点击「下载模板」。可以直接导入，无需采集节点。主机至少填 IP 或主机名，桶清单需填写桶名称。文件支持 XLSX 或 UTF-8 CSV，最多 10 MB、2,000 行数据。
            </li>
            <li>
              <strong>上传并比对</strong>
              点击「选择文件」后点击「上传并比对」。核对总行数和对象存储桶数量，逐项检查「已匹配」「清单有未采集」「已采集清单无」。先确认文件属于当前项目。
            </li>
            <li>
              <strong>逐字段处理冲突</strong>
              打开「字段冲突」，核对每台主机的字段名及两侧数据，逐行选定「采集值」或「清单值」。发现文件有误时先修正文件，重新比对。
            </li>
            <li>
              <strong>确认合并并复核</strong>
              点击「确认合并」，核对新增主机、清单外、冲突处理和对象存储桶数量。回到主机或对象存储列表，抽查刚才选择的值。
            </li>
          </ol>
          <footer>合并后 <router-link to="#inventory">核对资源和字段来源 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'tasks'">
          <ol>
            <li>
              <strong>查看本次任务的执行结果</strong>
              在「采集任务」按任务名称和节点找到记录。点击「详情」，核对目标、进度和失败数量。列表暂时没有更新时点击「刷新」。
            </li>
            <li>
              <strong>只重试失败的目标</strong>
              查看「配置失败主机」，按原因检查连接、凭据或<router-link to="#credentials">SSH 指纹和权限</router-link>。任务结束且可重试时，点「重试失败」，选择凭据和失败目标后「确认重试」。在新任务中核对重试来源。
            </li>
            <li>
              <strong>单独核对性能采样</strong>
              配置任务已完成时，性能采样仍可能继续。查看「性能采样主机」的状态、最近成功时间和原因，检查「跳过主机」。需要提前结束时点击「停止采样」并核对状态。
            </li>
          </ol>
          <details>
            <summary>WinRM 未开启，或者需要取消、删除任务</summary>
            <p>目标没有启用 WinRM 时，可在对应失败行点「改用 Agent」，让目标主机管理员执行<router-link to="#agent-install">一键安装命令</router-link>。</p>
            <p>等待中或进行中的任务可以「取消」。任务结束、性能采样停止后才可删除记录。删除会永久移除任务记录和失败明细，请先完成核对。</p>
          </details>
          <footer>任务结束后 <router-link to="#inventory">核对资源与性能 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'inventory'">
          <ol>
            <li>
              <strong>按主机名或 IP 定位资源</strong>
              在「资源清单 → 主机」输入关键词，可按来源、应用、标签、运行状态和 Agent 状态组合筛选，点击「查询」。两种状态默认显示，可在「列设置」中分别隐藏。没有找到时，核对当前项目并点击「重置」。云同步过的主机在 IP 下方展示云侧公网地址，多个时显示首个与数量；用公网地址采集会合并到同一台主机。
            </li>
            <li>
              <strong>检查实际采到了什么</strong>
              点击主机名或「详情」。在「概览信息」查看更新时间、规格、角色、两种状态和字段来源。再按需检查中间件与数据库、进程列表、监听端口、磁盘与分区。
              <details>
                <summary>运行状态和 Agent 状态有什么区别？</summary>
                <p>运行状态反映最近一次云 API 同步时的开关机情况。核对「云端采集时间」，需要更新时重新同步。没有云端状态时显示「—」，筛选时选「无数据」。云厂商返回的状态暂时无法识别时显示「未知」。</p>
                <p>Agent 状态反映安装、停止或卸载记录。「未安装」表示没有安装记录。「已停止」只表示 Agent 停止采集，主机仍可能运行。</p>
              </details>
            </li>
            <li>
              <strong>查看性能曲线</strong>
              选择 7、14 或 30 天，核对 CPU、内存和网络等指标。遇到空白先查采样来源、最近成功时间和失败原因。单次配置采集不会启动持续采样，缺少样本也不能当作零负载。
            </li>
            <li>
              <strong>核对云资源和存储桶</strong>
              「云资源」按资源类型查看详情。「对象存储」按桶名、地域或厂商查找，核对对象数、容量与来源。需要更多字段时打开「列设置」。
            </li>
          </ol>
          <footer>数据不全时 <router-link to="#tasks">排查采集失败 →</router-link> <router-link to="#cloud">核对云 API 缺失项 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'maintenance'">
          <ol>
            <li>
              <strong>确认要停止的采集方式</strong>
              无代理性能采样在<router-link to="#tasks">采集任务</router-link>中停止。管理主机上的 Agent 时，打开「资源清单 → 主机」，点击对应行的「Agent」，或进入详情点击「Agent 控制」。
            </li>
            <li>
              <strong>核对主机名和 IP 后再发指令</strong>
              要保留已安装程序，选「停止采集」。要移除程序，选「卸载 Agent」。确认操作后查看「最近指令」。
            </li>
            <li>
              <strong>等待执行回执</strong>
              「已下发，等待确认」表示仍在等待目标主机响应。看到「执行成功」后刷新主机详情。「执行失败」时查看原因，「已过期，未确认」时先核实节点连接和主机实际状态，再决定是否重试。
            </li>
          </ol>
          <details>
            <summary>卸载后为什么还显示 Agent 来源</summary>
            <p>来源保留历史采集记录，当前安装情况以「Agent 状态」为准。需要重装或更新时，重新生成安装令牌并执行安装。更新采集节点不会升级已安装的 Agent。</p>
          </details>
          <footer>重新安装 <router-link to="#agent-install">选择安装方式 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'node-upgrade'">
          <ol>
            <li>
              <strong>先确认升级窗口和备份</strong>
              控制台升级后，再逐台更新采集节点。先确认没有运行中的采集或采样任务。用 <code>systemctl cat cma-node</code> 确认路径，安全备份配置、证书和数据目录。不要重新执行注册命令。
            </li>
            <li>
              <strong>下载并校验对应架构的程序</strong>
              在节点的同一个 Bash 终端执行以下命令。先把示例网址换成可信控制台的 Web 地址。私有 CA 环境可为两条 curl 命令加上 <code>--cacert</code> 和 CA 文件路径。
              <pre><code>console='https://console.example.com'
work=$(mktemp -d) &amp;&amp; (
  set -e
  cd "$work"
  case "$(uname -m)" in
    x86_64|amd64) arch=amd64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) echo '不支持该架构'; exit 1 ;;
  esac
  url="$console/api/v1/public/nodes/bin/cma-node-linux-$arch"
  curl -fsSL "$url" -o cma-node
  curl -fsSL "$url.sha256" -o cma-node.sha256
  sha256sum -c cma-node.sha256 &amp;&amp; mv cma-node verified
)</code></pre>
              没有 sha256sum 时可用 <code>shasum -a 256 -c</code>。下载或校验失败时停止操作，保留现有程序。
            </li>
            <li>
              <strong>替换程序，重启并核对心跳</strong>
              以下命令适用于默认安装路径。自定义部署请使用实际路径。保留 <code>/etc/cma/node.yaml</code> 和 <code>/var/lib/cma</code>。
              <pre><code>test -n "$work" &amp;&amp; test -f "$work/verified" &amp;&amp; (
  set -e
  sudo cp -p /usr/local/bin/cma-node "$work/cma-node.bak"
  sudo systemctl stop cma-node
  sudo install -m 0755 "$work/verified" /usr/local/bin/cma-node
  sudo systemctl start cma-node
  systemctl status cma-node --no-pager
  sudo journalctl -u cma-node -n 100 --no-pager
)</code></pre>
              在「采集任务 → 采集节点」确认重新上线且心跳更新。版本显示相同时，可比对已安装文件和下载文件的 SHA-256。
            </li>
          </ol>
          <details>
            <summary>地址冲突、回滚或注销节点</summary>
            <p>升级时旧地址会自动合并。出现冲突时，在 node.yaml 中核实并仅保留正确的 <code>agent_advertise_addr</code>，重启服务。文件值优先于环境变量 <code>CMA_NODE_AGENT_ADVERTISE_ADDR</code>。关闭监听或探测失败时控制台保留上次地址。</p>
            <p>如需回滚，停止服务，恢复 <code>$work/cma-node.bak</code> 和升级前备份的配置，再启动服务并核对心跳。节点证书有效期一年，到期前 30 天自动续签。</p>
            <p>仅在节点退役时点击「注销」。注销会让证书失效并断开连接，再接入需要重新注册。</p>
          </details>
          <footer>需要部署新节点 <router-link to="#node-register">接入采集节点 →</router-link></footer>
        </template>

        <template v-else-if="topic.id === 'audit'">
          <ol>
            <li>
              <strong>查找关键操作</strong>
              在「项目设置 → 审计日志」按操作类型和日期范围查询。核对时间、操作人、对象与详情，有结果时可「导出 CSV」。管理员可在「租户管理」或「账号管理」中查看对应的「管理审计」。
            </li>
            <li>
              <strong>归档前核对项目范围</strong>
              核实资源清单和任务结果，处理仍在运行的采集、采样和待确认指令。需要移除主机程序时，先<router-link to="#maintenance">卸载 Agent 并核对回执</router-link>。
            </li>
            <li>
              <strong>项目经理归档或恢复项目</strong>
              在「项目设置 → 项目信息」核对客户、项目名称和数据保留期，点击「归档」并确认。归档后项目只读。需要继续操作时，由项目经理在同一位置点击「取消归档」。
            </li>
          </ol>
          <footer>开始下一个项目 <router-link to="#project">选择或创建项目 →</router-link></footer>
        </template>
      </article>
    </el-card>
  </div>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import IconArrow from '~icons/ri/arrow-right-s-line'
  import IconOpen from '~icons/ri/arrow-right-up-line'
  import { menuRoutes, visibleMenus } from '@/router/menu'
  import { useSession } from '@/stores/session'
  import NetworkDiagram from './NetworkDiagram.vue'

  const groups = [
    {
      title: '开始使用',
      items: [
        { id: 'start', title: '快速开始', page: 'projects' },
        { id: 'account', title: '账号开通与激活', page: '' },
        { id: 'project', title: '项目与成员', page: 'projects' }
      ]
    },
    {
      title: '采集准备',
      items: [
        { id: 'network', title: '网络架构与端口', page: 'discovery-tasks' },
        { id: 'node-register', title: '接入采集节点', page: 'discovery-tasks' },
        { id: 'credentials', title: '凭据与 SSH 指纹', page: 'discovery-tasks' }
      ]
    },
    {
      title: '获取资源',
      items: [
        { id: 'direct', title: 'SSH / WinRM 采集', page: 'discovery-tasks' },
        { id: 'agent-install', title: '安装 Agent', page: 'discovery-tasks' },
        { id: 'cloud', title: '云 API 同步', page: 'discovery-tasks' },
        { id: 'import', title: '导入资源清单', page: 'discovery-inventory' }
      ]
    },
    {
      title: '核对与维护',
      items: [
        { id: 'tasks', title: '任务进度与失败重试', page: 'discovery-tasks' },
        { id: 'inventory', title: '资源详情与性能曲线', page: 'discovery-inventory' },
        { id: 'maintenance', title: '停止或卸载 Agent', page: 'discovery-inventory' },
        { id: 'node-upgrade', title: '更新采集节点', page: 'discovery-tasks' },
        { id: 'audit', title: '项目审计与归档', page: 'project' }
      ]
    }
  ]
  const networkColumns = ['源地址', '目的地址', '协议与目的端口', '用途']
  const networkRules = [
    ['用户终端', '平台 Web', 'HTTPS 443', '登录与操作'],
    ['采集节点', '平台 Web', 'HTTPS 443', '节点注册、程序下载'],
    ['采集节点', '平台节点接入地址', 'gRPC 9090（mTLS）', '心跳、任务下发、数据上报'],
    ['采集节点', 'Linux 目标主机', 'SSH 22', 'Linux 采集、批量安装'],
    ['采集节点', 'Windows 目标主机', 'WinRM 5985（HTTP）或 5986（HTTPS）', 'Windows 采集、批量安装'],
    ['采集节点', '云厂商 API', 'HTTPS 443', '云资源同步'],
    ['目标主机', '平台 Web', 'HTTPS 443', '下载 Agent 安装脚本、程序和证书'],
    ['目标主机 Agent', '采集节点', 'gRPC 8443（TLS / mTLS）', '申请证书、持续上报、接收控制指令']
  ]

  const choices = [
    { id: 'direct', name: 'SSH / WinRM', use: '已有主机登录权限，采集配置或持续观察性能' },
    { id: 'agent-install', name: 'Agent', use: '允许在主机安装程序，需要持续上报性能和连接数据' },
    { id: 'cloud', name: '云 API', use: '有云账号只读凭据，按地域同步资源和历史指标' },
    { id: 'import', name: '导入清单', use: '已有 Excel 或 CSV 文件，录入资源或补齐字段' }
  ]

  const route = useRoute()
  const router = useRouter()
  const session = useSession()
  const topics = groups.flatMap(group => group.items)
  const topic = computed(() => topics.find(item => item.id === route.hash.slice(1)) ?? topics[0])
  const entry = computed(() => {
    const { id, page } = topic.value
    const menus = visibleMenus(menuRoutes, session.can, { hasProject: !!session.projectId, adminLevel: session.adminLevel })
    if (id === 'account') return menus.find(item => item.meta?.admin)
    if (page.startsWith('discovery-') && id !== 'tasks' && id !== 'inventory' && !session.can('TASK')) return
    return menus.find(item => item.name === page)
  })
  const article = ref<HTMLElement>()
  watch(topic, () => article.value?.focus({ preventScroll: true }), { flush: 'post' })

  function selectTopic(id: string) {
    void router.push({ hash: '#' + id })
  }
</script>

<style scoped lang="scss">
  .help {
    min-width: 0;

    :deep(.el-card__body) {
      display: grid;
      grid-template-columns: 210px minmax(0, 1fr);
      grid-template-rows: minmax(0, 1fr);
      padding: 0;
      overflow: hidden;
    }
  }

  aside {
    padding: 20px 14px;
    overflow: auto;
    border-right: 1px solid var(--art-card-border);

    h3, h4 {
      padding-inline: 12px;
    }

    h4 {
      margin: 20px 0 6px;
      font-size: 12px;
      font-weight: 500;
      color: var(--art-gray-600);
    }

    .compact {
      display: none;
    }
  }

  a {
    color: var(--theme-color);
    text-decoration: none;

    &:hover {
      text-decoration: underline;
    }
  }

  nav a {
    display: block;
    padding: 8px 12px;
    line-height: 20px;
    color: var(--art-gray-800);
    border-radius: var(--radius-xs);

    &:hover {
      text-decoration: none;
      background: var(--art-gray-100);
    }

    &.selected {
      font-weight: 600;
      color: var(--theme-color);
      background: var(--el-color-primary-light-9);
    }
  }

  article {
    min-width: 0;
    padding: 28px clamp(24px, 5%, 72px);
    overflow: auto;
    line-height: 1.8;
    color: var(--art-gray-700);
    overflow-wrap: anywhere;
    outline: none;

    > * {
      max-width: 820px;
      margin-inline: auto;
    }
  }

  header, footer, .open-page {
    display: flex;
    flex-wrap: wrap;
    gap: 8px 16px;
    align-items: center;
  }

  header {
    justify-content: space-between;
    padding-bottom: 16px;
    border-bottom: 1px solid var(--art-card-border);

    h2 {
      margin: 0;
      font-size: 20px;
      font-weight: 600;
      color: var(--art-gray-900);
    }
  }

  .open-page {
    gap: 3px;
  }

  ol {
    padding: 0;
    margin-block: 24px;
    list-style: none;
    counter-reset: step;
  }

  li {
    position: relative;
    padding-left: 38px;
    counter-increment: step;

    &::before {
      position: absolute;
      top: 1px;
      left: 0;
      width: 24px;
      height: 24px;
      font-size: 13px;
      font-weight: 600;
      line-height: 24px;
      color: var(--theme-color);
      text-align: center;
      content: counter(step);
      background: var(--el-color-primary-light-9);
      border-radius: 50%;
    }

    & + li {
      margin-top: 22px;
    }

    strong {
      display: block;
      margin-bottom: 4px;
      font-size: 15px;
      font-weight: 600;
      color: var(--art-gray-900);
    }
  }

  .table-wrap {
    position: relative;
    container-type: inline-size;
    margin-top: 12px;
    overflow: hidden;
    border: 1px solid var(--art-card-border);
    border-radius: var(--radius-page);
  }

  .net-table {
    width: 100%;
    font-size: 13px;
    line-height: 1.6;
    border-collapse: collapse;

    th, td {
      padding: 8px 12px;
      text-align: left;
      vertical-align: top;
    }

    th {
      font-weight: 600;
      color: var(--art-gray-900);
      white-space: nowrap;
      background: var(--art-gray-100);
    }

    td:nth-child(-n + 2) { white-space: nowrap; }

    tr + tr td {
      border-top: 1px solid var(--art-card-border);
    }
  }

  @container (width < 650px) {
    .net-table {
      display: block;

      thead { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
      td:nth-child(-n + 2) { white-space: normal; }
      tbody, tr { display: block; }
      tr { padding-block: 6px; }
      tr + tr { border-top: 1px solid var(--art-card-border); }
      tr + tr td { border-top: 0; }

      td {
        display: grid;
        grid-template-columns: 104px minmax(0, 1fr);
        gap: 6px;
        padding-block: 3px;

        &::before {
          content: attr(data-label);
          color: var(--art-gray-700);
          font-weight: 500;
        }
      }
    }
  }

  .choices {
    margin-top: 12px;
    overflow: hidden;
    border: 1px solid var(--art-card-border);
    border-radius: var(--radius-page);

    a {
      display: grid;
      grid-template-columns: 120px 1fr auto;
      gap: 12px;
      align-items: center;
      padding: 12px 16px;

      & + a {
        border-top: 1px solid var(--art-card-border);
      }

      &:hover, &:focus-visible {
        text-decoration: none;
        background: var(--art-gray-100);
      }

      span {
        color: var(--art-gray-700);
      }
    }
  }

  dl {
    display: grid;
    grid-template-columns: max-content 1fr;
    gap: 8px 16px;
    padding: 12px 16px;
    margin: 10px 0 0;
    background: var(--art-gray-100);
    border-radius: var(--radius-page);
  }

  dt, summary {
    font-weight: 500;
    color: var(--art-gray-900);
  }

  dd {
    margin: 0;
  }

  details {
    margin-top: 12px;
    border-top: 1px solid var(--art-card-border);

    summary {
      padding-top: 12px;
      cursor: pointer;
    }

    p {
      margin: 8px 0 0;
    }
  }

  code {
    font-size: 13px;
    color: var(--art-gray-900);
  }

  pre {
    padding: 12px 16px;
    margin: 10px 0;
    overflow-x: auto;
    line-height: 1.6;
    background: var(--art-gray-100);
    border-radius: var(--radius-xs);
  }

  footer {
    padding-top: 16px;
    margin-top: 24px;
    border-top: 1px solid var(--art-card-border);
  }

  @media (width <= 800px) {
    .help :deep(.el-card__body) {
      grid-template-columns: minmax(0, 1fr);
      grid-template-rows: auto minmax(0, 1fr);
    }

    aside {
      display: flex;
      gap: 12px;
      align-items: center;
      padding: 12px 16px;
      border-right: none;
      border-bottom: 1px solid var(--art-card-border);

      h3 {
        flex-shrink: 0;
        padding: 0;
      }

      nav {
        display: none;
      }

      .compact {
        display: inline-flex;
        min-width: 0;
      }
    }

    article {
      padding: 16px;
    }

    .choices a {
      grid-template-columns: 1fr auto;
      gap: 2px;
      padding: 10px 12px;

      span {
        grid-column: 1;
      }

      .el-icon {
        grid-area: 1 / 2 / 3;
      }
    }

    dl {
      grid-template-columns: 1fr;
      gap: 4px;
    }
  }
</style>
