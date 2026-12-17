#!/usr/bin/env python3
"""T2-12 测试环境验证：容器数量/健康、SSH 连通性、二级跳板链路、连接夹具与 Windows 主机。"""
import argparse
import json
import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path


def run(cmd):
    return subprocess.run(cmd, capture_output=True, text=True)


def read_expected_containers(state_dir):
    expected = {}
    lines = (state_dir / "containers.tsv").read_text(encoding="utf-8").splitlines()
    for line in lines[1:]:
        if not line.strip():
            continue
        parts = line.split("\t")
        expected[parts[0]] = parts[1]
    return expected


def check_containers(expected):
    proc = run([
        "docker", "ps", "--filter", "label=cma.testlab=1",
        "--format", '{{.Names}}\t{{.Label "cma.testlab.role"}}\t{{.Status}}',
    ])
    if proc.returncode != 0:
        return {"ok": False, "error": proc.stderr.strip(), "expected": len(expected),
                "running": 0, "healthy": 0, "missing": list(expected), "extra": [], "by_role": {}}
    actual = {}
    for line in proc.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            actual[parts[0]] = {"role": parts[1], "status": parts[2]}
    missing = [name for name in expected if name not in actual]
    extra = [name for name in actual if name not in expected]
    healthy = sum(1 for name in expected if name in actual and "healthy" in actual[name]["status"])
    by_role = {}
    for name, meta in actual.items():
        if name in expected:
            by_role[meta["role"]] = by_role.get(meta["role"], 0) + 1
    ok = not missing and not extra and healthy == len(expected)
    return {
        "ok": ok,
        "expected": len(expected),
        "running": len(actual),
        "healthy": healthy,
        "missing": missing,
        "extra": extra,
        "by_role": by_role,
    }


def check_ssh(lib_dir, state_dir, image, edge_network):
    cmd = [
        "docker", "run", "--rm", "--network", edge_network,
        "-v", "%s:/testlab:ro" % state_dir,
        "-v", "%s:/testlab-src:ro" % lib_dir,
        "--entrypoint", "python3", image,
        "/testlab-src/verify_ssh.py",
        "--config", "/testlab/ssh_config",
        "--inventory", "/testlab/inventory.tsv",
    ]
    proc = run(cmd)
    if proc.returncode not in (0, 1) or not proc.stdout.strip():
        return {"ok": False, "error": (proc.stderr or proc.stdout).strip()[:500],
                "total": 0, "passed": 0, "failed": 0, "groups": {}, "failures": []}
    try:
        data = json.loads(proc.stdout.strip().splitlines()[-1])
    except json.JSONDecodeError as exc:
        return {"ok": False, "error": "解析 SSH 验证结果失败: %s" % exc,
                "total": 0, "passed": 0, "failed": 0, "groups": {}, "failures": []}
    data["ok"] = proc.returncode == 0 and data.get("failed", 1) == 0
    return data


def check_fixtures(fixtures):
    counts = {8080: 0, 3306: 0}
    errors = []
    for listener in fixtures["listeners"]:
        proc = run(["docker", "exec", listener["host"], "ss", "-tnH", "state", "established"])
        if proc.returncode != 0:
            errors.append("%s: %s" % (listener["host"], proc.stderr.strip()[:200]))
            continue
        for line in proc.stdout.splitlines():
            tokens = line.split()
            local = tokens[2] if len(tokens) >= 4 else ""
            if ":" not in local:
                local = next((t for t in tokens if ":" in t), "")
            if ":" not in local:
                continue
            try:
                port = int(local.rsplit(":", 1)[1])
            except ValueError:
                continue
            if port in counts:
                counts[port] += 1
    expected_cross = fixtures["cross_connections"]
    expected_db = fixtures["db_connections"]
    ok = not errors and counts[8080] == expected_cross and counts[3306] == expected_db
    return {
        "ok": ok,
        "cross": {"actual": counts[8080], "expected": expected_cross},
        "db": {"actual": counts[3306], "expected": expected_db},
        "errors": errors,
    }


def check_windows(lib_dir, state_dir):
    configured = Path(os.environ.get("TESTLAB_WINDOWS_HOSTS", state_dir / "windows-hosts.tsv"))
    if not configured.exists():
        return {"configured": False, "ok": True, "status": "skipped",
                "reason": "未配置 Windows 主机清单（用户提供 4 台真实主机后填写）"}
    proc = run(["python3", str(lib_dir / "verify_windows.py"),
                "--hosts", str(configured), "--json"])
    if not proc.stdout.strip():
        return {"configured": True, "ok": False, "status": "failed",
                "error": (proc.stderr or proc.stdout).strip()[:500]}
    try:
        data = json.loads(proc.stdout.strip().splitlines()[-1])
    except json.JSONDecodeError as exc:
        return {"configured": True, "ok": False, "status": "failed",
                "error": "解析 Windows 验证结果失败: %s" % exc}
    data["ok"] = proc.returncode == 0
    data["status"] = "passed" if data["ok"] else "failed"
    data["hosts_file"] = str(configured)
    return data


def main():
    parser = argparse.ArgumentParser(description="验证 T2-12 测试环境")
    parser.add_argument("--dir", required=True, help="deploy/testlab 目录")
    parser.add_argument("--state-dir", required=True)
    args = parser.parse_args()

    lab_dir = Path(args.dir).resolve()
    state_dir = Path(args.state_dir).resolve()
    lib_dir = lab_dir / "lib"
    plan = json.loads((state_dir / "inventory.json").read_text(encoding="utf-8"))
    fixtures = json.loads((state_dir / "fixtures.json").read_text(encoding="utf-8"))
    expected = read_expected_containers(state_dir)

    containers = check_containers(expected)
    ssh = check_ssh(lib_dir, state_dir, plan["image"], plan["networks"]["edge"]["name"])
    fixture_result = check_fixtures(fixtures)
    windows = check_windows(lib_dir, state_dir)

    groups = ssh.get("groups", {})
    jump_chain = {
        "via_jump_hosts": groups.get("jump_targets", {}).get("total", 0),
        "passed": groups.get("jump_targets", {}).get("passed", 0),
        "jump_hosts": groups.get("jump_hosts", {}).get("passed", 0),
    }
    overall_ok = (
        containers["ok"]
        and ssh.get("ok", False)
        and fixture_result["ok"]
        and windows.get("ok", False)
    )
    result = {
        "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "ok": overall_ok,
        "image": plan["image"],
        "linux_hosts": plan["summary"]["linux_total"],
        "direct_hosts": plan["summary"]["direct"],
        "jump_target_hosts": plan["summary"]["via_jump"],
        "jump_hosts": plan["summary"]["jump_hosts"],
        "containers": containers,
        "ssh": ssh,
        "jump_chain": jump_chain,
        "fixtures": fixture_result,
        "windows": windows,
    }
    (lab_dir / "verify-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (state_dir / "verify-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    print("容器：%d/%d 运行，%d 健康（%s）" % (
        containers["running"], containers["expected"], containers["healthy"],
        "通过" if containers["ok"] else "失败"))
    print("SSH：%d/%d 通过（直连 %d/%d，经二级跳板 %d/%d，跳板机 %d/%d）" % (
        ssh.get("passed", 0), ssh.get("total", 0),
        groups.get("direct", {}).get("passed", 0), groups.get("direct", {}).get("total", 0),
        groups.get("jump_targets", {}).get("passed", 0), groups.get("jump_targets", {}).get("total", 0),
        groups.get("jump_hosts", {}).get("passed", 0), groups.get("jump_hosts", {}).get("total", 0)))
    print("夹具：跨主机连接 %d/%d，数据库连接 %d/%d" % (
        fixture_result["cross"]["actual"], fixture_result["cross"]["expected"],
        fixture_result["db"]["actual"], fixture_result["db"]["expected"]))
    if windows.get("configured"):
        print("Windows 主机：%d/%d 通过" % (windows.get("passed", 0), windows.get("total", 0)))
    else:
        print("Windows 主机：跳过（%s）" % windows.get("reason", ""))
    if ssh.get("failures"):
        for item in ssh["failures"][:10]:
            print("  SSH 失败 %s (%s): %s" % (item["name"], item["access"], item["error"]))
    print("结果：%s（已写入 %s）" % ("通过" if overall_ok else "失败", lab_dir / "verify-result.json"))
    return 0 if overall_ok else 1


if __name__ == "__main__":
    sys.exit(main())
