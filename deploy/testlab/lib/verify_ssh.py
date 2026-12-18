#!/usr/bin/env python3
"""在测试网络内验证全部测试主机的 SSH 连通性与主机名（T2-12）。

运行在加入 cma-testlab-edge 网络的辅助容器内，使用 /testlab/ssh_config 与
/testlab/inventory.tsv（含经二级跳板机的 ProxyJump 配置）。输出 JSON 到 stdout。
"""
import argparse
import json
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path


def load_inventory(path):
    rows = []
    lines = Path(path).read_text(encoding="utf-8").splitlines()
    header = lines[0].split("\t")
    for line in lines[1:]:
        if not line.strip():
            continue
        values = line.split("\t")
        rows.append(dict(zip(header, values)))
    return rows


def check_host(row, config):
    cmd = [
        "ssh", "-F", config, "-o", "BatchMode=yes", "-o", "ConnectTimeout=5",
        row["name"], "hostname",
    ]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
    except subprocess.TimeoutExpired:
        return row, False, "timeout"
    if proc.returncode != 0:
        return row, False, (proc.stderr or proc.stdout).strip()[:200]
    actual = proc.stdout.strip()
    if actual != row["name"]:
        return row, False, "hostname=%s" % actual
    return row, True, ""


def main():
    parser = argparse.ArgumentParser(description="验证测试主机 SSH 连通性")
    parser.add_argument("--config", default="/testlab/ssh_config")
    parser.add_argument("--inventory", default="/testlab/inventory.tsv")
    args = parser.parse_args()

    rows = load_inventory(args.inventory)
    results = []
    with ThreadPoolExecutor(max_workers=10) as pool:
        for row, ok, error in pool.map(lambda r: check_host(r, args.config), rows):
            results.append((row, ok, error))

    groups = {
        "linux": {"total": 0, "passed": 0},
        "direct": {"total": 0, "passed": 0},
        "jump_targets": {"total": 0, "passed": 0},
        "jump_hosts": {"total": 0, "passed": 0},
    }
    failures = []
    for row, ok, error in results:
        if row["role"] == "linux":
            keys = ["linux"]
            if row["access"] == "direct":
                keys.append("direct")
            elif row["access"] == "jump2":
                keys.append("jump_targets")
        else:
            keys = ["jump_hosts"]
        for key in keys:
            groups[key]["total"] += 1
            if ok:
                groups[key]["passed"] += 1
        if not ok:
            failures.append({"name": row["name"], "access": row["access"], "error": error})

    passed = sum(1 for _, ok, _ in results if ok)
    output = {
        "total": len(results),
        "passed": passed,
        "failed": len(results) - passed,
        "groups": groups,
        "failures": failures,
    }
    print(json.dumps(output, ensure_ascii=False))
    return 0 if not failures else 1


if __name__ == "__main__":
    sys.exit(main())
