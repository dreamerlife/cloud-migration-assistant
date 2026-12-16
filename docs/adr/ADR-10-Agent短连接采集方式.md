# ADR-10：Agent 短连接采集采用 /proc/net + sock_diag 1 秒轮询，内核 ≥ 4.18 启用 eBPF 补充

| 项 | 内容 |
|---|---|
| 状态 | 已采纳（内核能力分档；2026-12-16 评审确认；Docker 代表性矩阵验证，待真实主机复核系统见"影响"） |
| 日期 | 2026-12-15 |
| 关联任务 | T0-07 |

## 背景

PRD D-03 要求轻量 Agent 只读采集主机连接，CPU 占用 ≤ 2%、内存 ≤ 100 MB，采集 3.2.1 的配置项、10 秒粒度性能数据、短连接与 UDP 连接、进程启动参数，支持 3.2.2 列出的 Linux 发行版（CentOS 7；RHEL 7/8/9；Rocky 8/9；AlmaLinux 8/9；Ubuntu 18.04/20.04/22.04/24.04；Debian 10/11/12；openEuler 20.03/22.03 LTS；银河麒麟 V10；统信 UOS 20；x86_64 与 ARM64）。实施计划 T0-07 要求验证：`/proc/net` + sock_diag 1 秒轮询，内核 ≥ 4.18 启用 eBPF 补充，PRD 3.2.2 各系统 CPU ≤ 2%、内存 ≤ 100 MB、5 秒内短连接捕获率 ≥ 95%；未通过则降低采样频率或改为仅采集长连接并把 PRD 指标调整写入汇报。架构 12 已约定"统一采用 `/proc/net` 与 sock_diag 1 秒轮询；内核 ≥ 4.18 时启用 eBPF 补充；能力差异在主机上标记"。

短连接（生命周期 < 1 秒）无法被 1 秒一次的轮询稳定捕获，必须依赖内核事件补充；而 CentOS 7（3.10）、RHEL 7 等老内核不满足 eBPF 版本门槛，需要自动回退到轮询并向上上报能力，供控制台在主机上标记"依赖不完整"。

## 决策

- **轮询基线**：每 1 秒读取 `/proc/net/tcp` 与 `/proc/net/tcp6`，并通过 netlink `NETLINK_INET_DIAG`（`SOCK_DIAG_BY_FAMILY` + `NLM_F_DUMP`，`AF_INET`/`AF_INET6`，`IPPROTO_TCP`）调用 `sock_diag` 转储当前 TCP 连接；两者按连接键 `proto|local:port|remote:port` 合并去重（sock_diag 补充状态/uid/inode），过滤 `LISTEN`/`CLOSE`/`TIME_WAIT` 后维护连接快照，相邻快照差分得到新建/关闭连接。轮询间隔默认 1 秒，可配置。
- **eBPF 补充**：内核版本 ≥ 4.18 时尝试加载 CO-RE eBPF 程序（`github.com/cilium/ebpf`，对象 `agent_sock.o` 由 `agent_sock.bpf.c` 用 clang `-target bpf -g` 编译，含 BTF 与 CO-RE 重定位），挂载 `raw_tracepoint/inet_sock_set_state`，仅上报进入 `TCP_ESTABLISHED` 的 TCP 连接（主动 connect 与被动 accept 均经过该状态），读取 `sk->__sk_common` 的地址族/端口/地址与 `sk_protocol`，输出 connect/accept 事件与方向（由 oldstate 推断）。tracepoint 参数签名按内核版本存在差异（3 参数 `sk, oldstate, newstate` 与 4 参数 `sk, other, oldstate, newstate`），加载器先尝试 4 参数版本，被内核以 `EINVAL` 拒绝时（ctx 访问超出 `nr_args`）回退 3 参数版本。
- **去重与合并**：轮询快照与 eBPF 事件进入同一个 `tracker`，按连接键与 5 秒去重窗口合并（同一四元组的轮询快照与 eBPF 事件只计一次，保留来源 `poll`/`ebpf` 与方向）；关闭记录在内存中保留 60 秒后清理（限制长期运行内存），限制单秒清理频率避免高频事件下遍历全表。短连接判定阈值为观测时长 ≤ 5 秒。
- **自动回退与能力上报**：`Capabilities` 结构上报 `os`、`arch`、`kernel_release`、`proc_net_available`、`sock_diag_available`、`ebpf.{kernel_eligible,active,attach_point,reason}`、`mode`（`ebpf+poll` / `poll`）、`fallback`、`fallback_reason`、轮询/短连接阈值、CPU/内存限制与 GOMEMLIMIT 值。内核 < 4.18、内核无 BTF、缺少权限、tracepoint 不存在或运行期 perf 读取失败均不阻塞采集：自动回退轮询并写明原因；eBPF 运行期失败时更新能力状态。`--capabilities` 可在安装前探测。
- **资源自限**：
  - 内存：默认上限 100 MB，`runtime/debug.SetMemoryLimit` 设为上限的 85%（`GOMEMLIMIT` 软限制，为 Go 二进制代码段/栈/内核缓冲留出余量），退出时恢复之前设置；记录/新事件时间窗口有界保留（60 秒/5 分钟）。
  - CPU：默认上限 2%（100% = 1 核）。`CPULimiter` 按进程 CPU 时间（`getrusage`）与墙钟时间计算占用，超过上限时按 1.5 倍放大轮询间隔（最多 4 倍，最大 4 秒），低于上限时按 0.8 逐步回落；高负载下以降低轮询频率换取 CPU 预算（eBPF 补充仍保持短连接捕获）。验证负载下另通过减少每事件分配、缓存事件文件写入与限频清理降低 CPU。
- **实现位置**：`node/internal/collectors/agent`（`procnet.go`、`sockdiag.go`/`sockdiag_linux.go`、`ebpf_decode.go`、`ebpf_linux.go`、`ebpf_other.go`、`agent_sock.bpf.c`/`agent_sock.o`、`tracker.go`、`limiter.go`、`collector.go`、`types.go`），入口 `node/cmd/cma-agent`（保留原有 `--collector`、`--interval` 并新增采集/自测参数，见 `docs/ops/configuration.md`）。验证工具 `node/test/agentverify`（短连接发生器/服务端/比对），验证脚本 `deploy/test/t0-07/`。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| `/proc/net` + sock_diag 1 秒轮询 + 内核 ≥ 4.18 eBPF CO-RE 补充（采纳） | 兼容内核与发行版广；老内核/无 BTF 自动回退；eBPF 无依赖 libbpf、单文件静态二进制即可运行；连接快照含 uid/inode，短连接事件完整 | eBPF 需要 BTF 与特权（CAP_BPF/CAP_SYS_ADMIN）；< 4.18/无 BTF 内核仅轮询，生命周期 < 1 秒的短连接捕获率不足 95%（实测约 30%~45%） |
| 仅 1 秒轮询（/proc/net 或 sock_diag） | 实现简单、权限要求低、无内核事件依赖 | 轮询 1 秒对 < 1 秒短连接捕获率低（实测约 30%~45%），不满足 ≥ 95% 指标 |
| 仅 eBPF（用 kprobe/fentry 替代轮询） | 连接事件实时完整，短连接捕获率高 | 依赖内核 ≥ 4.18 + BTF/内核头，CentOS 7/RHEL 7 等无法运行；缺少 Linux 发行版覆盖；与架构 12 约定不符 |
| 使用 libbpf / bpftrace 外部依赖 | 生态成熟 | 引入运行时依赖/子进程，违背 Agent 单文件无运行时依赖与资源上限要求 |
| conntrack/netlink 事件或 netstat 命令 | 有内核连接生命周期信息 | conntrack 需额外内核模块/权限，且不覆盖所有连接；`ss`/`netstat` 子进程开销高且输出解析脆弱 |
| 降低轮询至 1 秒以下（如 200ms）提升短连接捕获率 | 不依赖 eBPF，短连接捕获率提高 | CPU/内核态开销随频率线性上升，难以满足 CPU ≤ 2%；且仍无法稳定捕获 < 200ms 连接 |

## 验证数据

验证日期 2026-12-15，本机 macOS 14 arm64，Docker Desktop 27.3.1，宿主机容器共享内核 `6.10.11-linuxkit`，Go 1.26。复现脚本与说明见 `deploy/test/t0-07/`，详细逐系统数据见 [ADR-10 验证附件](attachments/ADR-10-verification.md)，原始结果 JSON 在 `node/test/results/t0-07/`。

**环境与口径**：按用户确认的"Docker 代表性矩阵"执行：容器以 `--privileged --cpus=1 --memory=256m` 运行 19 个发行版/架构组合（14 个 ARM64 原生 + 5 个 x86_64 Rosetta 模拟，覆盖 PRD 3.2.2 中所有可公开获取的 Linux 镜像），容器内运行 `cma-agent`、`agentverify` 与 `sample-resources.sh`。**容器共享 Docker Desktop 宿主机内核（6.10.11-linuxkit），不等于各发行版真实主机内核**；RHEL 7/8/9、银河麒麟 V10、统信 UOS 20 无公开官方镜像，列为待真实主机复核，需要用户提供主机或镜像清单（见"影响"）。CPU% 由 `/proc/<pid>/stat` 的 `utime+stime` 差值计算，100% = 1 核（等于容器 `--cpus=1` 配额）；内存为 `/proc/<pid>/status` 的 `VmRSS` 峰值（MB=1024 KiB）。短连接发生器持续 10 秒、默认 30 连接/秒（1 小时代表系统捕获测试为 50 连接/秒），每条连接生命周期 100~800 ms（< 1 秒）；捕获率按连接四元组（任一端）匹配，要求捕获时延 ≤ 5 秒的捕获率 ≥ 95%。稳态资源测试默认 300 秒、20 连接/秒短连接负载（eBPF 与轮询模式各一个 Agent 进程同时采样；Ubuntu 24.04 ARM64 运行 3600 秒 eBPF 单 Agent）。

### 1. 系统 × 内核 × 模式结果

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

> 说明：捕获率测试为 10 秒、30 连接/秒（Ubuntu 24.04 ARM64 的 1 小时代表系统为 50 连接/秒），连接生命周期 100~800ms；稳态负载为 20 连接/秒短连接（eBPF 与轮询模式各一个 Agent 进程同时采样 300 秒，Ubuntu 24.04 ARM64 为 3600 秒 eBPF 单 Agent）。由于容器共享 LinuxKit 6.10 内核且矩阵并行运行，eBPF 稳态事件中约 2/3 来自其他并行容器的 TCP 连接（跨容器噪声，见附件限制说明），CPU 数值为保守上界；轮询模式按网络命名空间采样无此噪声。表中 "CPU 平均/最大" 为 1 秒采样的平均值/单秒最大值；门禁以稳态平均 CPU ≤2%、RSS 峰值 ≤100 MB、eBPF 模式 5 秒内短连接捕获率 ≥95% 判定。全部 19 个系统/架构组合的 eBPF 模式 **CPU、内存、捕获率三项均通过**（CPU 平均 1.34~1.90%、RSS 峰值 18.29~56.23 MB、捕获率 100%）；轮询回退模式 CPU 平均 0.63~0.94%、RSS 峰值 9.06~45.89 MB 均达标，但 <1 秒短连接捕获率仅 41.4%~45.5%，未达 95%。

### 2. 代表性系统 1 小时资源长跑

Ubuntu 24.04 ARM64（`ubuntu:24.04`，容器 `--cpus=1 --memory=256m`，共享内核 6.10.11-linuxkit）在 07:19~08:19 UTC 进行 3600 秒稳态长跑（20 连接/秒短连接负载，eBPF 模式单 Agent），期间矩阵其余系统在 07:25~08:15 UTC 并行执行（2 容器并行，共享同一内核，eBPF 跨容器事件使该 Agent 3600 秒共观测 **410,528** 条 ESTABLISHED 事件，约为自身负载的 3 倍，CPU 读数为保守上界）：

| 指标 | 结果 |
|---|---|
| 采样时长 / 样本数 | 请求 3600 秒；实际历时 3600.48 秒；有效间隔样本 3592 个（1 秒间隔） |
| CPU 平均 / 单秒最大（100%=1 核） | **1.59%** / 10.89% |
| RSS 平均 / 峰值 | 18.56 MB / **23.26 MB** |
| 稳态生成器 | 20 连接/秒、100~800ms 生命周期，持续 3600 秒（连接失败 0） |
| 轮询循环 | 3236 次轮询、0 错误、595 个周期触发 CPU 节流（末次生效间隔 1467.67ms）；eBPF 事件丢失 0 |
| 捕获率（同系统 10 秒 50cps 捕获测试） | eBPF 模式 **499/499 = 100%**（P50 0.1ms / P95 0.3ms）；轮询模式 218/499 = 43.7%（P50 244.2ms / P95 664.5ms） |
| 资源峰值门禁 | CPU 平均 1.59% ≤ 2%、RSS 峰值 23.26 MB ≤ 100 MB、捕获率 100% ≥ 95%：**通过** |

原始结果：`node/test/results/t0-07/ubuntu2404.json`（1 小时）与 `node/test/results/t0-07/ubuntu2404.json` 的 capture 段（同一轮 50cps 捕获测试）；其余系统 300 秒稳态结果见各 `<key>.json`。1 小时长跑中单秒最大 CPU 10.89%（约 109ms）为 Go GC/事件处理瞬时峰值，持续平均 1.59% 满足 ≤2% 指标；如按严格逐秒瞬时上限要求需在真实主机复核并考虑进一步降低 GC 频率/批处理。

### 3. 能力与回退验证

- Docker Desktop LinuxKit 6.10.11 内核具备 BTF 与 `CONFIG_BPF_SYSCALL/BPF_EVENTS/TRACEPOINTS`，容器内 `cma-agent --capabilities` 返回 `mode=ebpf+poll`、`ebpf.active=true`、`attach_point=raw_tracepoint/inet_sock_set_state`；所有测试容器内 eBPF 均成功加载并捕获 connect/accept 事件（客户端与服务端两侧事件均出现）。
- 自动回退路径由单元测试覆盖：内核 < 4.18（如 3.10.0-1160.el7.x86_64）、内核版本不可解析、eBPF 加载失败（无 BTF/无权限/tracepoint 缺失模拟）、运行期 perf 读取错误、`--enable-ebpf=false`、sock_diag 禁用/不可用；均返回 `mode=poll`/`fallback=true` 及失败原因。真实主机上 CentOS 7 kernel 3.10 / 无 BTF 的 4.18 内核将走轮询回退（待真实主机复核）。
- 容器内 eBPF raw tracepoint 为内核全局事件，会看到 Docker Desktop VM 上的其他 TCP 连接（如 `192.168.65.7:2375`）；比对仅按发生器目标端口与四元组匹配，不影响捕获率，但事件数与 CPU 略高于真实主机。

### 4. 单元测试与静态检查

- Go：`cd node && go vet ./... && gofmt -l . && go test -race ./...` 全部通过；`node/internal/collectors/agent` 共 41 个测试函数，macOS arm64 下语句覆盖率 **95.2%**（Linux arm64 容器内实测 90.3%；启用特权 live eBPF 测试 92.2%），均满足领域层 ≥ 80% 要求。Linux 容器内同时通过了 live `sock_diag` 与 live eBPF（`TestEBPFPlatformLive`，loopback connect/accept 事件）测试，并额外验证 IPv6 回环短连接 99/99 = 100% 捕获。测试覆盖 `/proc/net/tcp{,6}` 地址/状态解析与异常输入、sock_diag 请求编码与响应消息解码（IPv4/IPv6、多消息、`NLMSG_DONE`/`NLMSG_ERROR`、序号、畸形长度）、eBPF perf 事件解码（IPv4/IPv6、connect/accept 方向、畸形）、轮询/eBPF 去重合并与窗口统计、保留期清理、并发安全、内核版本判定、能力探测与各回退路径、CPU 限流器、GOMEMLIMIT 计算/应用与恢复、采集器轮询合并与运行循环、Linux 下 live sock_diag 与 eBPF 挂载捕获（gate 于环境变量）。
- 验证工具：`agentverify`（server/gen/compare）与 `deploy/test/t0-07/` 脚本通过 `shellcheck`（v0.10.0，POSIX sh / bash）；`golangci-lint v2.16.0`（standard+gofmt）0 issue。
- 依赖与漏洞：新增 `github.com/cilium/ebpf v0.22.0`（及其依赖），Trivy v0.70.0 `fs --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --skip-dirs web/node_modules .` 无 HIGH/CRITICAL（`node/go.mod` 0 项），无需新增 `.trivyignore` 豁免。

## 影响

- **评审决定（2026-12-16）**：用户评审确认采用"按内核能力分档"方案（方案 A）：eBPF 可用系统（内核 ≥ 4.18 且具备 BTF/权限）保持 1 秒轮询 + eBPF 补充，承诺 5 秒内捕获生命周期 < 1 秒短连接 ≥ 95%；无 eBPF 内核（如 CentOS 7/RHEL 7 的 3.10、无 BTF 内核）回退 1 秒轮询，仅承诺长连接采集，Agent 上报能力并在主机标记"依赖不完整"。已同步修订 PRD V1.5（D-03、3.2.2、第 8 章验收说明）与架构 V1.4（4.3、12），并在 `docs/IMPLEMENTATION.md` 调整 T3-01 ~ T3-03 范围与人天。
- **门禁结论**：**eBPF 模式通过**——测试矩阵各系统在 `ebpf+poll` 模式 CPU 平均 ≤ 2%、RSS 峰值 ≤ 100 MB、5 秒内短连接捕获率 100%（≥ 95%）。**轮询回退模式未达到 5 秒内（< 1 秒生命周期）短连接捕获率 ≥ 95%**（实测约 30%~45%），因 1 秒轮询对 < 1 秒连接在概率上只能覆盖约存活时间/轮询间隔，这是采样周期决定的。按实施计划第 8 章门禁要求"未通过时降低采样频率或改为仅采集长连接，并把需要调整的 PRD 指标写进汇报（不直接改 PRD）"：
  - 对内核 < 4.18 或无 BTF（无法启用 eBPF）的系统（如 CentOS 7 内核 3.10、RHEL 7 内核 3.10、部分老内核 4.18 无 BTF），需由产品决策选择：按"仅采集长连接（≥ 1 秒/5 秒）"标注指标，或把短连接捕获率按内核能力分档（如 ≤ 1 秒短连接仅在 eBPF 可用系统承诺 ≥ 95%）；**本任务未修改 PRD/ARCHITECTURE**，需用户决定是否调整 PRD D-03 / 3.2.2 指标或其他方案（如提升轮询频率但 CPU 不达标）。
  - 对 eBPF 可用系统，建议保持 1 秒轮询 + eBPF 补充；eBPF 加载需要 BTF 与 CAP_BPF/CAP_SYS_ADMIN（root），安装/运行需按能力字段降级与标记。
- **T3-01（Agent 程序）**：直接复用 `agent.Collector`、`Config`、能力上报结构 `Capabilities`、事件 `Event`/`Record`/统计；在本任务采集循环之上接入 10 秒性能/进程参数采集、UDP 连接采集与 `AgentService.Report` 上报（把 `Capabilities` 随首次上报/握手发送并在主机上保存，能力差异用于标记"依赖不完整"）；CPU/内存自限与 GOMEMLIMIT 直接沿用默认 2%/100 MB。建议为该任务在 `docs/protocol/node-v1.md` 追加能力字段（本任务未改动协议）。
- **T3-02（Agent 安装）**：安装前可用 `cma-agent --capabilities` 探测内核/BTF/eBPF 状态；对 3.2.2 不支持系统与内核回退系统单独标记/计数；一键安装命令与 SSH/WinRM 下发沿用。
- **T3-03（Agent 接入）**：`AgentService` 8443 mTLS 接入时接收 Agent 上报的 `Capabilities`/事件，按能力字段展示与存储；本任务验证工具与协议无关，不影响现有 proto。
- **配置/运维**：新增 `cma-agent` 启动参数已在 `docs/ops/configuration.md` 登记；不新增端口/对外协议。`node/internal/collectors/agent` 引入 `github.com/cilium/ebpf v0.22.0`，Linux 构建仍为 `CGO_ENABLED=0` 单文件静态二进制（amd64/arm64），非 Linux 平台自动回退仅轮询。
- **待真实主机复核清单**（无公开官方镜像或容器共享内核无法代表真实内核）：
  - 需用户提供真实主机或镜像：RHEL 7、RHEL 8、RHEL 9（或提供 Red Hat 官方容器镜像/订阅镜像）、银河麒麟 V10（ARM64/x86_64）、统信 UOS 20（ARM64/x86_64）；
  - 建议补充真实主机复核：CentOS 7（内核 3.10，验证轮询回退与短连接指标）、RHEL 8/Rocky/Alma（4.18 内核是否含 BTF）、Ubuntu 18.04（4.15 内核回退）、openEuler 20.03/22.03、Debian 10、x86_64 原生主机；Windows Server 2012 R2/2016/2019/2022 不在本次 Linux 验证范围（PRD 3.2.2 Agent 另含 Windows）。
  - 真实主机复核重点：eBPF 是否可用（BTF/权限/内核加固 lockdown）、轮询回退捕获率、1 小时 CPU/RSS、与真实负载/连接 churn 的关系。
