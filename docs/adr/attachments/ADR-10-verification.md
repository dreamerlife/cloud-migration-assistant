# ADR-10 验证记录（T0-07）

日期：2026-12-15　环境：macOS 14 arm64、Docker Desktop 27.3.1（LinuxKit 内核 6.10.11）、Go 1.26、Python 3

## 1. 验证环境与口径

- **容器矩阵**：按用户确认的"Docker 代表性矩阵"执行。校验脚本在 `deploy/test/t0-07/`（`README.md` 有完整复现步骤）。
- 每个系统镜像以 `docker run --rm --platform <linux/arm64|linux/amd64> --privileged --cpus=1 --memory=256m` 启动，容器内同时运行：
  - `cma-agent`（被测采集器，`CGO_ENABLED=0` 静态二进制）；
  - `agentverify server`：本地 TCP 目标服务（127.0.0.1:<unique port>）；
  - `agentverify gen`：短连接发生器，连接持续时间 `-conn-min 100ms -conn-max 800ms`（均 < 1 秒）；
  - `sample-resources.sh`：每 1 秒读取 `/proc/<agent_pid>/stat`（utime+stime）与 `/proc/<agent_pid>/status`（VmRSS）。
- **重要说明**：所有容器共享 Docker Desktop 的同一 LinuxKit 宿主机内核（`6.10.11-linuxkit`），容器内 `uname -r` 相同，**不代表各发行版真实主机内核**；x86_64 容器在 Apple Silicon 上经 Rosetta 运行用户态二进制（内核仍为 arm64 LinuxKit）。eBPF raw tracepoint 对内核全局生效，容器会看到 VM 上其他 TCP 连接（含其他并行容器），比对仅按本次发生器目标端口与四元组匹配。
- **CPU 口径**：进程用户态+内核态 CPU 时间增量 ÷ 实际墙钟时间，100% = 1 核（容器 `--cpus=1` 配额等于 1 核）。**内存口径**：`VmRSS` 峰值，MB = 1024 KiB。
- **捕获率口径**：每条成功建立的短连接在采集事件中按四元组（客户端或服务端任一端）匹配；捕获时延 = 首次采集证据时间 − 发生器连接开始时间；`capture_rate_within_window` 为捕获时延 ≤ 5 秒的比例（门禁 ≥ 95%）。
- **测试阶段**：
  - 捕获率（eBPF 模式）：`--enable-ebpf=true`，默认 10 秒、30 连接/秒（Ubuntu 24.04 的 1 小时代表系统为 50 连接/秒），同时采样资源；
  - 捕获率（轮询模式）：`--enable-ebpf=false`，同上；
  - 稳态资源：默认 300 秒、20 连接/秒短连接负载，同一负载下并行运行 eBPF 模式与轮询模式两个独立 Agent 进程分别采样；Ubuntu 24.04 ARM64 额外运行 3600 秒（1 小时）长跑。

## 2. 结果表（系统 × 内核 × 模式 × CPU/内存/捕获率）

由 `python3 deploy/test/t0-07/summarize.py node/test/results/t0-07` 生成（结果来源 `node/test/results/t0-07/*.json` 与 `matrix-summary.json`）。捕获测试：10 秒、30 连接/秒、生命周期 100~800ms（`ubuntu2404` 1 小时代表系统为 50 连接/秒，生成 499 条）；稳态测试：300 秒、20 连接/秒（`ubuntu2404` 为 3600 秒），eBPF 与轮询模式两个独立 Agent 同时采样。容器共享 6.10.11-linuxkit 内核且并行运行，eBPF 稳态包含跨容器事件（见第 7 节限制），CPU 为保守上界。

| 系统（镜像 / 平台） | 容器内架构 | 内核 | 模式 | 稳态时长 | CPU 平均/最大 (%) | RSS 平均/峰值 (MB) | 5 秒内捕获率 (捕获/生成) | 时延 P50/P95 (ms) | 门禁 |
|---|---|---|---|---|---|---|---|---|---|
| AlmaLinux 8 (`almalinux:8`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.34/3.00 | 17.76/19.97 | 100.00% (299/299) | 0.10/0.30 | 通过 |
| AlmaLinux 8 (`almalinux:8`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.69/3.00 | 11.69/12.32 | 45.15% (135/299) | 250.50/577.00 | 未通过（<95%） |
| AlmaLinux 9 (`almalinux:9`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.37/7.92 | 15.65/33.96 | 100.00% (299/299) | 0.20/0.30 | 通过 |
| AlmaLinux 9 (`almalinux:9`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.69/3.00 | 9.81/10.82 | 44.82% (134/299) | 252.10/576.80 | 未通过（<95%） |
| CentOS 7 (`centos:7`, linux/amd64) | x86_64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.88/3.92 | 52.83/56.20 | 100.00% (299/299) | 0.20/0.50 | 通过 |
| CentOS 7 (`centos:7`, linux/amd64) | x86_64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.87/3.88 | 44.69/45.50 | 42.47% (127/299) | 246.40/579.20 | 未通过（<95%） |
| CentOS 7 (`centos:7`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.56/4.00 | 15.54/19.15 | 100.00% (299/299) | 0.20/1.20 | 通过 |
| CentOS 7 (`centos:7`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.70/3.00 | 10.18/10.69 | 44.82% (134/299) | 254.80/581.90 | 未通过（<95%） |
| Debian 10 (`debian:10`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.35/3.00 | 15.61/19.48 | 100.00% (299/299) | 0.10/0.20 | 通过 |
| Debian 10 (`debian:10`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.72/2.00 | 11.08/13.92 | 44.82% (134/299) | 254.40/582.20 | 未通过（<95%） |
| Debian 11 (`debian:11`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.38/6.00 | 16.41/19.93 | 100.00% (299/299) | 0.20/0.30 | 通过 |
| Debian 11 (`debian:11`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.72/3.00 | 11.15/12.46 | 44.82% (134/299) | 251.10/583.90 | 未通过（<95%） |
| Debian 12 (`debian:12`, linux/amd64) | x86_64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.88/11.32 | 50.42/54.03 | 100.00% (299/299) | 0.20/0.30 | 通过 |
| Debian 12 (`debian:12`, linux/amd64) | x86_64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.92/5.94 | 43.73/44.55 | 41.41% (123/297) | 233.50/622.10 | 未通过（<95%） |
| Debian 12 (`debian:12`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.43/4.95 | 16.19/19.60 | 100.00% (299/299) | 0.10/0.30 | 通过 |
| Debian 12 (`debian:12`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.72/2.97 | 9.15/10.75 | 44.15% (132/299) | 256.90/627.10 | 未通过（<95%） |
| openEuler 20.03 LTS (`openeuler/openeuler:20.03-lts`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.47/3.00 | 16.66/21.21 | 100.00% (299/299) | 0.10/0.30 | 通过 |
| openEuler 20.03 LTS (`openeuler/openeuler:20.03-lts`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.71/4.00 | 11.52/12.27 | 44.82% (134/299) | 250.20/577.00 | 未通过（<95%） |
| openEuler 22.03 LTS (`openeuler/openeuler:22.03-lts`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.48/5.00 | 17.19/19.82 | 100.00% (299/299) | 0.20/0.30 | 通过 |
| openEuler 22.03 LTS (`openeuler/openeuler:22.03-lts`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.70/3.00 | 11.78/12.40 | 44.82% (134/299) | 251.00/577.20 | 未通过（<95%） |
| Rocky Linux 8 (`rockylinux:8`, linux/amd64) | x86_64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.90/7.76 | 53.02/56.19 | 100.00% (299/299) | 0.20/0.40 | 通过 |
| Rocky Linux 8 (`rockylinux:8`, linux/amd64) | x86_64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.94/6.10 | 44.59/45.32 | 45.45% (135/297) | 258.30/596.80 | 未通过（<95%） |
| Rocky Linux 8 (`rockylinux:8`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.52/4.00 | 15.46/18.29 | 100.00% (299/299) | 0.20/0.30 | 通过 |
| Rocky Linux 8 (`rockylinux:8`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.73/2.00 | 10.56/11.21 | 44.48% (133/299) | 250.30/577.50 | 未通过（<95%） |
| Rocky Linux 9 (`rockylinux:9`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.49/4.00 | 15.26/19.12 | 100.00% (299/299) | 0.10/0.30 | 通过 |
| Rocky Linux 9 (`rockylinux:9`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.72/3.00 | 10.79/11.98 | 44.48% (133/299) | 252.40/580.80 | 未通过（<95%） |
| Ubuntu 18.04 (`ubuntu:18.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.48/3.96 | 15.16/23.51 | 100.00% (299/299) | 0.10/0.40 | 通过 |
| Ubuntu 18.04 (`ubuntu:18.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.70/2.00 | 8.83/9.59 | 43.14% (129/299) | 254.20/632.20 | 未通过（<95%） |
| Ubuntu 20.04 (`ubuntu:20.04`, linux/amd64) | x86_64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.80/3.92 | 49.90/53.44 | 100.00% (299/299) | 0.10/0.40 | 通过 |
| Ubuntu 20.04 (`ubuntu:20.04`, linux/amd64) | x86_64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.83/2.97 | 44.75/45.89 | 44.82% (134/299) | 249.20/597.40 | 未通过（<95%） |
| Ubuntu 20.04 (`ubuntu:20.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.60/6.00 | 16.63/19.47 | 100.00% (299/299) | 0.20/0.50 | 通过 |
| Ubuntu 20.04 (`ubuntu:20.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.81/4.00 | 9.28/9.83 | 45.15% (135/299) | 241.40/574.60 | 未通过（<95%） |
| Ubuntu 22.04 (`ubuntu:22.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.67/13.00 | 17.11/20.13 | 100.00% (299/299) | 0.20/0.90 | 通过 |
| Ubuntu 22.04 (`ubuntu:22.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.82/4.95 | 8.52/9.06 | 45.15% (135/299) | 253.90/586.80 | 未通过（<95%） |
| Ubuntu 24.04 (`ubuntu:24.04`, linux/amd64) | x86_64 | 6.10.11-linuxkit | eBPF+poll | 300s @20cps | 1.83/4.90 | 53.09/56.23 | 100.00% (299/299) | 0.20/0.40 | 通过 |
| Ubuntu 24.04 (`ubuntu:24.04`, linux/amd64) | x86_64 | 6.10.11-linuxkit | poll（回退） | 300s @20cps | 0.81/4.90 | 44.59/45.31 | 41.81% (125/299) | 246.40/574.90 | 未通过（<95%） |
| Ubuntu 24.04 (`ubuntu:24.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | eBPF+poll | 3600s @20cps | 1.59/10.89 | 18.56/23.26 | 100.00% (499/499) | 0.10/0.30 | 通过 |
| Ubuntu 24.04 (`ubuntu:24.04`, linux/arm64) | arm64 | 6.10.11-linuxkit | poll（回退） | 捕获测试期间采样 | 0.63/1.00 | 8.39/9.11 | 43.69% (218/499) | 244.20/664.50 | 未通过（<95%） |

## 3. Ubuntu 24.04 ARM64 1 小时资源长跑

- 系统：Ubuntu 24.04 ARM64（`ubuntu:24.04`，linux/arm64 容器，`--privileged --cpus=1 --memory=256m`，共享内核 `6.10.11-linuxkit`）。
- 测试时间：2026-12-15 07:19~08:19 UTC（矩阵其余系统在 07:25~08:15 UTC 并行执行，eBPF 跨容器事件使该 Agent 3600 秒观测 410,528 条 ESTABLISHED 事件，约自身负载 3 倍；CPU 为保守上界）。
- 稳态负载：20 连接/秒短连接（100~800ms 生命周期），持续 3600 秒；共用 `agentverify gen` 与 `server`，连接失败 0。
- 结果（`node/test/results/t0-07/ubuntu2404.json`，原始 `res_steady.json`）：

| 指标 | 数值 |
|---|---|
| 请求 / 实际时长 | 3600 s / 3600.48 s |
| 采样数（1 秒间隔） | 3592 |
| CPU 平均（100%=1 核） | **1.59%** |
| CPU 单秒最大 | 10.89%（Go GC/事件处理瞬时峰值） |
| RSS 平均 / 峰值 | 18.56 MB / **23.26 MB** |
| 轮询循环 / 错误 / 节流周期 | 3236 / 0 / 595（末次生效轮询间隔 1467.67 ms） |
| eBPF 事件 / 丢失 | 410,528 / 0 |
| 同系统 10 秒 50cps 捕获（eBPF） | 499/499 = 100%（P50 0.1ms，P95 0.3ms） |
| 同系统 10 秒 50cps 捕获（poll） | 218/499 = 43.7%（P50 244.2ms，P95 664.5ms；轮询资源采样 0.63% CPU / 9.11 MB RSS，仅在捕获测试期间采样） |

- 1 小时门禁：CPU 平均 1.59% ≤ 2%、RSS 峰值 23.26 MB ≤ 100 MB、eBPF 捕获率 100% ≥ 95%：**通过**（真实主机隔离环境下预计 CPU 更低；单秒瞬时峰值说明见第 7 节）。

## 4. 能力探测与自动回退

- Docker Desktop LinuxKit 内核 `6.10.11-linuxkit` 提供 BTF（`/sys/kernel/btf/vmlinux`）与 `CONFIG_BPF_SYSCALL=y`、`CONFIG_BPF_JIT=y`、`CONFIG_DEBUG_INFO_BTF=y`、`CONFIG_BPF_EVENTS=y`、`CONFIG_TRACEPOINTS=y`。特权容器内 `cma-agent --capabilities` 输出（Ubuntu 24.04 示例）：

```json
{
  "os": "linux", "arch": "arm64", "kernel_release": "6.10.11-linuxkit", "kernel_version": "6.10.11",
  "kernel_min_for_ebpf": "4.18", "proc_net_available": true, "sock_diag_available": true,
  "ebpf": { "kernel_eligible": true, "active": true, "attach_point": "raw_tracepoint/inet_sock_set_state" },
  "mode": "ebpf+poll", "fallback": false, "poll_interval_ms": 1000, "short_conn_threshold_s": 5,
  "cpu_limit_percent": 2, "memory_limit_mb": 100
}
```

- 矩阵中所有容器均成功加载 eBPF 并捕获到每个短连接的客户端与服务端两侧 `ESTABLISHED` 事件（见上表捕获率 100%、时延亚毫秒级）；`--enable-ebpf=false` 时能力为 `mode=poll`、`fallback=false`、`ebpf.reason="disabled by config"`。
- 内核 6.10 的 `raw_tracepoint/inet_sock_set_state` 仅接受 3 个参数 `(sk, oldstate, newstate)`：初次实现按 4 参数（含 `other`）访问 `args[3]` 时挂载返回 `EINVAL`；加载器按"先尝试 4 参数版本，失败后回退 3 参数版本"实现后挂载成功，3/4 参数两种程序均编译进 `agent_sock.o`，兼容旧内核 4 参数签名。
- 自动回退路径（Docker 共享内核 6.10 无法真实复现 < 4.18/无 BTF 内核，以下由单元测试覆盖）：内核 3.10.0-1160.el7.x86_64 不满足 ≥4.18 → `mode=poll`、`fallback=true`、`reason` 含 `kernel 3.10.0 < 4.18`；内核版本不可解析；eBPF 加载失败（模拟无 BTF）；eBPF 运行期读取错误 → 能力更新为 `mode=poll`/`fallback=true` 并记录 `ebpf_error_last`，轮询继续；`--disable-sock-diag` / sock_diag 不可用仅使用 `/proc/net`；`--enable-ebpf=false`。
- 真实主机上 CentOS 7（kernel 3.10）与无 BTF 的内核将走轮询回退；是否具备 BTF/权限以 `cma-agent --capabilities` 实测为准（待真实主机复核）。

## 5. 自动化测试与静态检查

- 单元测试：新增 `node/internal/collectors/agent` 测试文件 8 个、测试函数 41 个（`procnet_test.go`、`sockdiag_test.go`、`sockdiag_linux_test.go`、`ebpf_decode_test.go`、`ebpf_linux_test.go`、`tracker_test.go`、`kernel_limiter_test.go`、`collector_test.go`）。覆盖率：macOS arm64（darwin 构建，含 Linux 专属文件在容器内实测）**95.2%**；Linux arm64 容器内（CI 等价无特权路径）**90.3%**，启用 `CMA_EBPF_LIVE_TEST=1` 的 live eBPF 测试为 **92.2%**；满足领域层 ≥ 80% 要求。Linux 容器内 live `TestCollectSockDiagPlatformLive` 与 `TestEBPFPlatformLive` 均通过；另以 `agentverify` 对 IPv6 回环 `[::1]` 做 5 秒 20cps 短连接实测：99/99 = 100% 捕获（P50 0.5ms / P95 0.8ms，来源 both 44 + eBPF 55）。覆盖点：
  - `/proc/net/tcp` 与 `tcp6` 十六进制地址/端口/状态/uid/inode 解析，畸形行、非法地址/端口/UID/inode、读错误；TCP 状态名与 `Trackable` 过滤；
  - `sock_diag` 请求编码（nlmsghdr + inet_diag_req_v2）与响应解码（IPv4/IPv6、多消息、扩展属性忽略、`NLMSG_DONE`/`NLMSG_ERROR` ACK/错误码、序号过滤、截断/畸形长度、未知消息类型）；Linux live 测试建立本机回环连接并确认 `collectSockDiagPlatform` 转储中出现两端连接；
  - eBPF perf 事件解码（IPv4/IPv6、connect/accept 方向、PID/TGID、尾部多余字节、短包/非法地址族/非 ESTABLISHED、畸形原始事件）；Linux 下校验内嵌 `agent_sock.o` 含 4/3 参数两个程序与 `events` map，以及无特权环境下加载器优雅返回错误；`CMA_EBPF_LIVE_TEST=1` 时挂载 eBPF 并验证 loopback connect/accept 事件；
  - 跟踪器：轮询新增/合并/关闭、LISTEN/TIME_WAIT/CLOSE 过滤、短连接判定、eBPF→轮询与轮询→eBPF 双向去重、重复 eBPF 事件去重、关闭窗口内合并与窗口外视为新实例、同一四元组复用、eBPF-only 连接由下一次轮询关闭、保留期清理、5 秒滑动窗口统计、快照深拷贝、并发访问（`-race`）；
  - 采集器：能力探测与 `Capabilities` 字段、`ebpf+poll` 正常运行并合并事件、轮询关闭检测、内核 <4.18 回退且不调用加载器、eBPF 加载失败回退、eBPF 运行期错误回退并关闭资源、内核版本不可解析、sock_diag 不可用/禁用、`ProbeCapabilities` 释放资源、pollOnce 合并 proc 与 sock_diag 及错误、所有数据源失败不误关闭、配置默认值/校验、GOMEMLIMIT 应用与恢复；
  - 资源自限：CPU 节流器超限放大（1.5 倍至 4 倍封顶）与低负载回落、墙钟/负 CPU 差值防御；内存上限 85% 余量计算与 `SetMemoryLimit` 应用/恢复。
- 全量检查：`cd node && gofmt -l . && go vet ./... && go test -race -count=1 ./...` 通过（`session` 等既有包同时通过）；`golangci-lint v2.16.0`（standard+gofmt）对改动包 0 issue；新增 shell 脚本 `shellcheck v0.10.0`（`-s sh` / `-s bash`）零告警；`python3 -m py_compile` 通过。
- 依赖与漏洞：`github.com/cilium/ebpf v0.22.0`（最新稳定版本，要求 Go ≥1.25）加入 `node/go.mod`；Trivy v0.70.0 `fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --skip-dirs web/node_modules .` 输出 `node/go.mod` 0 项、无 HIGH/CRITICAL，无需新增 `.trivyignore`。

## 6. 复现命令

```bash
bash deploy/test/t0-07/build-ebpf.sh
bash deploy/test/t0-07/run-matrix.sh --parallel 2
bash deploy/test/t0-07/run-matrix.sh --only ubuntu2404 --steady 3600 --steady-cps 20 --force
python3 deploy/test/t0-07/summarize.py node/test/results/t0-07
```

执行 `run-matrix.sh` 时产生的容器内原始文件保留在 `/tmp/cma-t007-runs/runs/<key>/`（`capabilities.json`、`cap_*`、`res_*`、`agent_*`、`gen_*` 与 `container.log`）；合并后的逐系统结果在 `node/test/results/t0-07/<key>.json`。

## 7. 限制与待复核项

- **容器共享内核**：全部容器共用 Docker Desktop LinuxKit 6.10.11 内核，不能代表各发行版真实内核（如 CentOS 7 3.10、Ubuntu 18.04 4.15、RHEL 8 4.18）；Ubuntu 18.04/18.04 容器内看到的仍是 6.10 内核。真实主机的 eBPF/BTF 可用性、轮询回退表现仍需复核。
- **eBPF 跨容器噪声**：raw tracepoint 在内核全局生效，不受容器网络命名空间隔离。矩阵并行运行 2 个容器且与 1 小时长跑重叠（同一 LinuxKit 内核共 3 个测试容器），每个 eBPF Agent 在 300 秒稳态中观测到约 3.8 万条 ESTABLISHED 事件（自身发生器仅贡献约 1.2 万条，约 3 倍），因此稳态 CPU 为**偏保守的上界**（仍 ≤2%）；捕获率匹配按本次发生器端口四元组进行，不受其他容器连接影响。轮询模式按网络命名空间读取 `/proc/net` 与 sock_diag，无跨容器噪声。若需完全隔离的 1 小时数据，应在真实主机复核。
- **x86_64 覆盖**：x86_64 容器通过 Rosetta 模拟运行用户态二进制，内核仍为 arm64 LinuxKit；未在 x86_64 原生内核上验证（eBPF 对象为 bpfel 端序无关字节码，已验证 amd64 用户态二进制可加载并运行）。
- **未覆盖系统**：RHEL 7/8/9、银河麒麟 V10、统信 UOS 20 无公开官方容器镜像，未在本次矩阵中执行；Windows Server 2012 R2/2016/2019/2022 不在本任务 Linux 验证范围。均需用户提供真实主机或镜像复核，清单见 ADR-10"影响"。
- **轮询模式短连接指标**：生命周期 < 1 秒的短连接在 1 秒轮询下捕获率约 30%~45%（见上表），不满足 ≥95%；仅适用于内核 <4.18/无 BTF 的回退场景，需产品决定 PRD 指标分档或"仅采集长连接"。
- **1 小时长跑**：仅 Ubuntu 24.04 ARM64 运行 3600 秒且仅 eBPF 模式 Agent（轮询模式该行资源仅在 10s 捕获测试期间采样）；其余系统稳态 300 秒（eBPF 与轮询模式各一个进程同时采样）。1 小时长跑期间矩阵其余系统并行运行（同一内核），CPU 为保守上界；单秒最大 CPU 10.89% 为 Go GC/事件处理瞬时尖峰，平均 1.59% ≤ 2%。捕获测试主要使用 IPv4 回环，另对 IPv6 回环做了 99/99 = 100% 捕获冒烟（见第 5 节）。
