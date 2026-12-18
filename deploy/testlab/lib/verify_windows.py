#!/usr/bin/env python3
"""验证用户提供的真实 Windows 测试主机（T2-12）。

主机清单为 TSV，列：名称、IP、版本、WinRM 端口、SSH 端口、SSH 用户、SSH 私钥、
WinRM 用户、WinRM 密码；无某项时填 "-"。凭据只放在 state/windows-hosts.tsv（已 gitignore），
不写入仓库、日志或验证结果。
"""
import argparse
import json
import socket
import subprocess
import sys
from pathlib import Path


def load_hosts(path):
    hosts = []
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 4:
            raise ValueError("Windows 主机清单列数不足（需要 9 列，缺失项用 -）: " + raw)
        parts += ["-"] * (9 - len(parts))
        hosts.append({
            "name": parts[0], "ip": parts[1], "version": parts[2],
            "winrm_port": parts[3], "ssh_port": parts[4],
            "ssh_user": parts[5], "ssh_key": parts[6],
            "winrm_user": parts[7], "winrm_password": parts[8],
        })
    return hosts


def tcp_check(host, port):
    try:
        sock = socket.create_connection((host, int(port)), timeout=3)
        sock.close()
        return True, ""
    except (OSError, ValueError) as exc:
        return False, str(exc)


def ssh_check(host, port, user, key):
    cmd = [
        "ssh", "-i", key, "-p", str(port),
        "-o", "BatchMode=yes", "-o", "ConnectTimeout=5",
        "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=/dev/null",
        "-o", "IdentitiesOnly=yes", "%s@%s" % (user, host), "hostname",
    ]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
    except subprocess.TimeoutExpired:
        return False, "timeout"
    if proc.returncode != 0:
        return False, (proc.stderr or proc.stdout).strip()[:200]
    return True, ""


def main():
    parser = argparse.ArgumentParser(description="验证 Windows 测试主机连通性")
    parser.add_argument("--hosts", required=True)
    parser.add_argument("--json", action="store_true", dest="as_json")
    args = parser.parse_args()

    hosts = load_hosts(args.hosts)
    results = []
    for host in hosts:
        item = {
            "name": host["name"], "ip": host["ip"], "version": host["version"],
            "winrm_port": host["winrm_port"], "winrm_ok": None, "winrm_error": "",
            "ssh_ok": None, "ssh_error": "", "ok": True,
        }
        if host["winrm_port"] != "-":
            ok, err = tcp_check(host["ip"], host["winrm_port"])
            item["winrm_ok"] = ok
            item["winrm_error"] = err
            if not ok:
                item["ok"] = False
        if host["ssh_port"] != "-" and host["ssh_user"] != "-" and host["ssh_key"] != "-":
            ok, err = ssh_check(host["ip"], host["ssh_port"], host["ssh_user"], host["ssh_key"])
            item["ssh_ok"] = ok
            item["ssh_error"] = err
            if not ok:
                item["ok"] = False
        if item["winrm_ok"] is None and item["ssh_ok"] is None:
            item["ok"] = False
            item["winrm_error"] = "未配置 WinRM 或 SSH 检查"
        results.append(item)

    output = {
        "configured": True,
        "total": len(results),
        "passed": sum(1 for r in results if r["ok"]),
        "failed": sum(1 for r in results if not r["ok"]),
        "hosts": results,
    }
    if args.as_json:
        print(json.dumps(output, ensure_ascii=False))
    else:
        for item in results:
            status = "PASS" if item["ok"] else "FAIL"
            print("%s  %s  %s  %s  winrm=%s ssh=%s" % (
                status, item["name"], item["ip"], item["version"],
                item["winrm_ok"], item["ssh_ok"]))
        print("Windows 测试主机：%d 通过，%d 失败" % (output["passed"], output["failed"]))
    return 0 if output["failed"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
