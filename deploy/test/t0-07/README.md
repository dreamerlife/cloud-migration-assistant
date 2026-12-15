# T0-07 Agent 短连接采集验证环境

仅用于 T0-07 / ADR-10 的技术验证，不属于生产部署。

## 目标与口径

验证 `node/internal/collectors/agent`（入口 `node/cmd/cma-agent`）：

- 采集：`/proc/net/tcp{,6}` 解析 + netlink `sock_diag`（`INET_DIAG`）1 秒轮询；内核 ≥ 4.18 且具备 BTF/权限时加载 CO-RE eBPF（`raw_tracepoint/inet_sock_set_state`）捕获 TCP 进入 `ESTABLISHED` 的事件，补充生命周期 < 1 秒的短连接；不可用时自动回退轮询并在能力结构上报原因。
- 指标：CPU ≤ 2%、内存 ≤ 100 MB、5 秒内短连接捕获率 ≥ 95%。
- **CPU 口径**：`sample-resources.sh` 读取 `/proc/<pid>/stat` 的 `utime+stime` 差值 ÷ 实际经过时间（自 `/proc/uptime`），100% = 1 个核。容器以 `--cpus=1` 运行，故 100% 也等于容器 CPU quota（单核）。
- **内存口径**：`/proc/<pid>/status` 的 `VmRSS`，1 MB = 1024 KiB，取采样峰值。
- **捕获率口径**：短连接发生器在连接生命周期 100~800 ms（< 1 秒）内随机，持续 `CAPTURE_DURATION` 秒、每秒 `CAPTURE_CPS` 次连接；`agentverify compare` 按连接四元组（任一端）与采集事件比对，要求捕获时延 ≤ 5 秒的捕获率 ≥ 95%。
  - 注意：容器共享 Docker Desktop 的宿主机内核（`6.10.11-linuxkit`），**不代表各发行版真实主机内核**；RHEL 7/8/9、银河麒麟 V10、统信 UOS 20 等无公开镜像，需在真实主机复核（清单见 ADR-10）。
  - eBPF raw tracepoint 在内核全局生效（不受网络命名空间隔离），容器内会看到 Docker Desktop VM 上的其他 TCP 连接；匹配时仅按本次发生器的目标端口与四元组比对，不影响捕获率计算，但会让 CPU/事件数略高于真实主机。

## 验证矩阵

镜像与平台定义见 `run-matrix.sh` 中 `SYSTEMS` 数组：

- ARM64 原生（Docker 平台 `linux/arm64`）：Ubuntu 18.04/20.04/22.04/24.04、Debian 10/11/12、Rocky Linux 8/9、AlmaLinux 8/9、openEuler 20.03/22.03 LTS。
- x86_64 补充（Docker 平台 `linux/amd64`，本机通过 Rosetta 模拟运行用户态二进制，内核仍为同一 LinuxKit 6.10）：
  CentOS 7（官方镜像仅 x86_64）、Ubuntu 20.04/24.04、Debian 12、Rocky Linux 8。
- 所有容器参数：`--privileged --cpus=1 --memory=256m`；能力探测需要 `CAP_BPF/CAP_SYS_ADMIN` 访问 eBPF/perf，sock_diag/proc 在特权容器内可用。
- 每个系统测试阶段：
  1. **捕获率（eBPF 模式）**：默认 10 秒、30 连接/秒、100~800ms 生命周期；同时 `sample-resources.sh` 采样 agent 资源。
  2. **捕获率（轮询模式）**：`--enable-ebpf=false`，同上；用于评估无 eBPF 内核（< 4.18/无 BTF）的回退表现。
  3. **稳态资源（eBPF 与轮询模式）**：默认 300 秒、20 连接/秒短连接负载；同一负载下同时运行 eBPF 模式与 `--enable-ebpf=false` 两个独立 Agent 进程，分别用 `sample-resources.sh` 每 1 秒采样 CPU/RSS。Ubuntu 24.04 ARM64 运行 3600 秒（1 小时）长跑（该次长跑仅运行 eBPF 模式 Agent；轮询模式稳态由其余系统 300 秒测试覆盖）。

## 复现

前置：Docker Desktop（`docker info` 可用）、Go（≥ 1.26）、Python 3、本机可拉取对应发行版镜像。

```bash
# 1) 重新编译 eBPF 对象（修改 agent_sock.bpf.c 后执行；仓库已包含编译产物 agent_sock.o）
bash deploy/test/t0-07/build-ebpf.sh

# 2) 单独构建某架构的 Linux 静态二进制与脚本到目录
bash deploy/test/t0-07/build-artifacts.sh /tmp/t007-stage arm64

# 3) 运行完整矩阵（默认并行 3 个容器，稳态 300 秒；结果写入 node/test/results/t0-07/）
bash deploy/test/t0-07/run-matrix.sh

# 只运行部分系统 / 平台：
bash deploy/test/t0-07/run-matrix.sh --only "ubuntu2204 debian12" --platform arm64
# 只跑轮询/跳过稳态等：
bash deploy/test/t0-07/run-matrix.sh --only ubuntu2204 --skip-steady
# 1 小时资源长跑（覆盖已有结果需加 --force）：
bash deploy/test/t0-07/run-matrix.sh --only ubuntu2404 --steady 3600 --force
# 强制重新运行已存在结果的系统：
bash deploy/test/t0-07/run-matrix.sh --force
```

原始运行文件（容器内 `/out` 目录：`capabilities.json`、`cap_ebpf.json`、`cap_poll.json`、`res_*.json`、`agent_*.json`、`gen_*.json`、日志）保留在 `/tmp/cma-t007-runs/runs/<system>/`；精简结果写入 `node/test/results/t0-07/<system>.json`（`aggregate.py` 合并）。`*.log` 不入库。

## 验证工具

| 工具/脚本 | 说明 |
|---|---|
| `node/test/agentverify` | 短连接发生器/服务端/比对工具：`server` 监听目标；`gen` 以 `-cps`、`-duration`、`-conn-min`、`-conn-max` 生成短连接并输出每条成功连接的四元组；`compare` 与 `cma-agent --events-out` 事件 JSONL 比对，计算总捕获率、5 秒内捕获率、时延分位数与来源（poll/eBPF） |
| `deploy/test/t0-07/sample-resources.sh` | POSIX sh 资源采样脚本（容器内运行）：读取 `/proc/<pid>/stat` 与 `/proc/<pid>/status`，逐秒统计 CPU%（100%=1 核）与 RSS（MB）；`--series` 可输出序列 |
| `deploy/test/t0-07/run-in-container.sh` | 容器内验证流程：能力探测 → eBPF/轮询捕获率测试 → 稳态资源测试 |
| `deploy/test/t0-07/run-matrix.sh` | 宿主机编排：构建静态二进制、并行启动各发行版容器、收集并聚合结果 |
| `deploy/test/t0-07/aggregate.py` | 合并单系统原始 JSON，生成 `node/test/results/t0-07/<key>.json` 与门禁判定字段 |
| `deploy/test/t0-07/build-ebpf.sh` | 使用临时 clang 镜像重新编译 `agent_sock.bpf.c` 生成 `agent_sock.o`（CO-RE BTF） |
| `deploy/test/t0-07/summarize.py` | 读取 `node/test/results/t0-07/*.json` 生成 ADR-10 结果表（Markdown）与 `matrix-summary.json` |
| `deploy/test/t0-07/build-artifacts.sh` | `CGO_ENABLED=0` 交叉编译 `cma-agent` 与 `agentverify`（arm64/amd64）并复制容器内脚本 |

`cma-agent` 新增验证用参数：`--capabilities`（打印能力 JSON 后退出）、`--duration`（运行时长）、`--events-out`（事件 JSONL）、`--summary-out`（汇总 JSON）、`--poll-interval`、`--enable-ebpf`、`--disable-sock-diag`、`--cpu-limit`、`--memory-limit-mb`、`--short-conn-threshold`、`--dedupe-window`、`--retention`、`--proc-net-dir`、`--cpuprofile`。
