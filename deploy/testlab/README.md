# 测试环境（T2-12）

本地测试主机池：Linux 70 台容器（60 台直连 + 10 台经二级跳板机）+ 2 台跳板机容器 + 连接夹具；Windows 使用用户提供的 4 台真实主机（可配置，凭据不入库）。不进入生产 compose，不进入默认 CI。

完整说明见 [docs/ops/testlab.md](../../docs/ops/testlab.md)。

## 快速开始

```bash
bash deploy/testlab/rebuild.sh          # 清理 → 启动 → 验证（约 1 分钟）
bash deploy/testlab/verify.sh           # 仅验证
bash deploy/testlab/down.sh             # 清理容器与网络（--purge 同时删除 state）
```

等价 Makefile 目标：`make testlab-rebuild`、`make testlab-up`、`make testlab-down`、`make testlab-verify`。

## 文件

| 路径 | 说明 |
|---|---|
| `up.sh` / `down.sh` / `rebuild.sh` / `verify.sh` | 启动、清理、一键重建、验证 |
| `image/` | 测试主机镜像（`debian:12-slim` + OpenSSH + 连接夹具脚本 `tcp_hold.py`） |
| `lib/plan.py` | 纯计算拓扑规划：生成 `state/inventory.json`、`inventory.tsv`、`containers.tsv`、`fixtures.json` 与两份 `ssh_config` |
| `lib/start_fixtures.py` | 在容器内启动连接夹具 |
| `lib/verify_lab.py` / `verify_ssh.py` / `verify_windows.py` | 验证容器、SSH 与二级跳板、连接夹具、Windows 主机 |
| `windows/hosts.example.tsv` | Windows 主机清单示例；复制到 `state/windows-hosts.tsv` 填写真实 4 台主机 |
| `fixtures/asset-import-10-diff.csv` | 含 10 条差异的导入清单（4 已匹配、4 字段冲突、2 清单有未采集） |
| `tests/test_plan.py` | 拓扑与夹具规划单元测试（`make test-scripts`，无需 Docker） |
| `verify-result.json` | 最近一次验证结果（2026-12-17 实测 72/72 容器、72/72 SSH、50+1 夹具通过） |
| `state/` | 运行时密钥、清单与结果（gitignore） |

## 接入要点

- 采集节点/测试容器需加入 `cma-testlab-edge` 网络，按 `state/inventory.json` 的容器 IP 访问 22 端口（macOS 宿主机不能直连容器网段）。
- 宿主手动调试：`ssh -F deploy/testlab/state/ssh_config.host cma-lab-linux-01 hostname`；经二级跳板：`ssh -F deploy/testlab/state/ssh_config.host cma-lab-linux-61 hostname`。
- 快速缩小池子：`TESTLAB_DIRECT_HOSTS=4 TESTLAB_JUMP_HOSTS=1 bash deploy/testlab/rebuild.sh`。
- Windows 主机：复制 `windows/hosts.example.tsv` 到 `state/windows-hosts.tsv` 填写后运行 `bash deploy/testlab/windows/verify-windows.sh`。
