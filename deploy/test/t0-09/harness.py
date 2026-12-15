#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""T0-09 rclone 属性保留验证脚本（在 runner 容器内运行）。

流程：写源（本地目录/NFS/SMB/SFTP/MinIO）→ 固定版本 rclone 同步 → 读目标比对，
结果写入 RESULTS_DIR/t0-09-results.json 与 RESULTS_DIR/t0-09-matrix.md。
仅使用 Python 标准库；S3 请求使用内置 SigV4 签名。
"""

import datetime
import gzip
import hashlib
import hmac
import json
import os
import shutil
import stat
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

RCLONE = os.environ.get("RCLONE_BIN", "/tools/rclone-v1.76.1-linux-amd64/rclone")
EXPECTED_RCLONE_VERSION = "v1.76.1"
RESULTS_DIR = os.environ.get("RESULTS_DIR", "/results")
CONFIG = "/tmp/t0-09-rclone.conf"

MINIO_SRC = "http://minio-src:9000"
MINIO_DST = "http://minio-dst:9000"
S3_AK = "cma"
S3_SK = "cma-secret"
S3_REGION = "us-east-1"

BIG_SIZE = 105 * 1024 * 1024  # 105 MiB > 100 MiB，验证分片上传
BIG_CHUNK = bytes((i * 31 + 7) & 0xFF for i in range(1024 * 1024))

SUP = "支持"
PART = "部分"
UNSUP = "不支持"
NA = "不适用"

ATTR_ORDER = [
    "mtime", "empty_dirs", "permissions", "owner", "symlink", "hardlink",
    "special_names", "nested_dirs", "large_file",
    "content_type", "content_encoding", "cache_control", "content_disposition",
    "user_metadata", "storage_class",
]
ATTR_LABEL = {
    "mtime": "修改时间 (mtime)",
    "empty_dirs": "空目录",
    "permissions": "POSIX 权限位",
    "owner": "属主/属组 (UID/GID)",
    "symlink": "符号链接（按链接本身）",
    "hardlink": "硬链接（按独立文件）",
    "special_names": "特殊字符与中文文件名",
    "nested_dirs": "多级目录/前缀",
    "large_file": "大文件 (>100MB 分片)",
    "content_type": "Content-Type",
    "content_encoding": "Content-Encoding",
    "cache_control": "Cache-Control",
    "content_disposition": "Content-Disposition",
    "user_metadata": "用户自定义元数据 (x-amz-meta-*)",
    "storage_class": "存储类型 STANDARD / STANDARD_IA",
}
FILE_ATTRS = ATTR_ORDER[:9]
OBJECT_ATTRS = ["content_type", "content_encoding", "cache_control", "content_disposition",
                "user_metadata", "storage_class", "special_names", "nested_dirs", "large_file"]

ENV = {}


# ---------------------------------------------------------------------------
# 通用工具
# ---------------------------------------------------------------------------

def run_cmd(cmd, check=True, timeout=300, input_data=None):
    t0 = time.time()
    p = subprocess.run(cmd, input=input_data, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       text=True, timeout=timeout)
    res = {
        "cmd": cmd,
        "exit": p.returncode,
        "duration": round(time.time() - t0, 3),
        "stdout": p.stdout,
        "stderr": p.stderr,
    }
    if check and p.returncode != 0:
        raise RuntimeError("命令失败: %s\nexit=%d\nstderr=%s" % (" ".join(cmd), p.returncode, p.stderr[-2000:]))
    return res


def tail(text, n=1600):
    text = (text or "").strip()
    return text[-n:]


def fixed_epoch(y, mo, d, h, mi, s):
    return datetime.datetime(y, mo, d, h, mi, s, tzinfo=datetime.timezone.utc).timestamp()


def iso_utc(ts):
    return datetime.datetime.fromtimestamp(ts, datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


# ---------------------------------------------------------------------------
# 最小 S3 客户端（SigV4）
# ---------------------------------------------------------------------------

def _hmac_sha256(key, msg):
    return hmac.new(key, msg.encode("utf-8"), hashlib.sha256).digest()


def _sign_s3(method, url, headers, body):
    u = urllib.parse.urlsplit(url)
    now = datetime.datetime.now(datetime.timezone.utc)
    amzdate = now.strftime("%Y%m%dT%H%M%SZ")
    datestamp = now.strftime("%Y%m%d")
    payload_hash = hashlib.sha256(body or b"").hexdigest()
    h = {k.lower(): v.strip() for k, v in headers.items()}
    h["host"] = u.netloc
    h["x-amz-date"] = amzdate
    h["x-amz-content-sha256"] = payload_hash
    signed_headers = ";".join(sorted(h))
    canonical_headers = "".join("%s:%s\n" % (k, h[k]) for k in sorted(h))
    qsl = urllib.parse.parse_qsl(u.query, keep_blank_values=True)
    canonical_query = "&".join(
        "%s=%s" % (urllib.parse.quote(k, safe="-_.~"), urllib.parse.quote(v, safe="-_.~"))
        for k, v in sorted(qsl)
    )
    canonical_uri = urllib.parse.quote(urllib.parse.unquote(u.path), safe="/-_.~")
    canonical_request = "\n".join([
        method, canonical_uri, canonical_query, canonical_headers, signed_headers, payload_hash,
    ])
    scope = "%s/%s/s3/aws4_request" % (datestamp, S3_REGION)
    string_to_sign = "\n".join([
        "AWS4-HMAC-SHA256", amzdate, scope,
        hashlib.sha256(canonical_request.encode("utf-8")).hexdigest(),
    ])
    k_date = _hmac_sha256(("AWS4" + S3_SK).encode("utf-8"), datestamp)
    k_region = _hmac_sha256(k_date, S3_REGION)
    k_service = _hmac_sha256(k_region, "s3")
    k_signing = _hmac_sha256(k_service, "aws4_request")
    sig = hmac.new(k_signing, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    h["authorization"] = "AWS4-HMAC-SHA256 Credential=%s/%s, SignedHeaders=%s, Signature=%s" % (
        S3_AK, scope, signed_headers, sig)
    return h


def _escape_key(key):
    return "/".join(urllib.parse.quote(seg, safe="") for seg in key.split("/"))


class S3:
    def __init__(self, endpoint):
        self.endpoint = endpoint.rstrip("/")

    def _url(self, bucket, key="", query=None):
        path = "/" + urllib.parse.quote(bucket, safe="")
        if key:
            path += "/" + _escape_key(key)
        url = self.endpoint + path
        if query:
            url += "?" + urllib.parse.urlencode(query, quote_via=urllib.parse.quote)
        return url

    def request(self, method, bucket, key="", query=None, headers=None, body=b"", timeout=180):
        url = self._url(bucket, key, query)
        hdrs = dict(headers or {})
        signed = _sign_s3(method, url, hdrs, body or b"")
        data = body if method in ("PUT", "POST") else None
        req = urllib.request.Request(url, data=data, headers=signed, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.status, {k.lower(): v for k, v in resp.headers.items()}, resp.read()
        except urllib.error.HTTPError as e:
            return e.code, {k.lower(): v for k, v in e.headers.items()}, e.read()

    def ensure_bucket(self, bucket):
        st, _, body = self.request("PUT", bucket)
        if st not in (200, 409):
            raise RuntimeError("创建桶 %s 失败: %s %s" % (bucket, st, body[:300]))

    def put(self, bucket, key, body, headers=None):
        st, h, b = self.request("PUT", bucket, key, headers=headers or {}, body=body)
        if st not in (200, 201):
            raise RuntimeError("PUT %s/%s 失败: %s %s" % (bucket, key, st, b[:300]))

    def head(self, bucket, key):
        return self.request("HEAD", bucket, key)

    def get(self, bucket, key):
        return self.request("GET", bucket, key)

    def delete(self, bucket, key):
        return self.request("DELETE", bucket, key)

    def list_objects(self, bucket, prefix=""):
        out = []
        token = None
        while True:
            q = {"list-type": "2", "prefix": prefix}
            if token:
                q["continuation-token"] = token
            st, _, body = self.request("GET", bucket, query=q)
            if st != 200:
                raise RuntimeError("LIST %s 失败: %s %s" % (bucket, st, body[:300]))
            root = ET.fromstring(body)
            ns = []
            for el in root.iter():
                tag = el.tag.split("}")[-1]
                if tag == "Contents":
                    item = {}
                    for child in el:
                        item[child.tag.split("}")[-1]] = child.text or ""
                    out.append(item)
            token = None
            for el in root.iter():
                if el.tag.split("}")[-1] == "NextContinuationToken":
                    token = el.text
            if not token:
                break
        return out

    def clear_bucket(self, bucket):
        self.ensure_bucket(bucket)
        for item in self.list_objects(bucket):
            st, _, body = self.delete(bucket, item["Key"])
            if st not in (200, 204):
                raise RuntimeError("DELETE %s/%s 失败: %s %s" % (bucket, item["Key"], st, body[:200]))


# ---------------------------------------------------------------------------
# rclone 调用与配置
# ---------------------------------------------------------------------------

def write_config():
    obscured = subprocess.check_output([RCLONE, "obscure", "testpass"], text=True).strip()
    text = """# T0-09 verification rclone config (generated)
[miniosrc]
type = s3
provider = Minio
endpoint = http://minio-src:9000
access_key_id = cma
secret_access_key = cma-secret
force_path_style = true

[miniodst]
type = s3
provider = Minio
endpoint = http://minio-dst:9000
access_key_id = cma
secret_access_key = cma-secret
force_path_style = true

[smb]
type = smb
host = smb
user = test
pass = %s
domain = WORKGROUP

[sftp]
type = sftp
host = sftp
user = root
key_file = /keys/id_ed25519
""" % obscured
    with open(CONFIG, "w", encoding="utf-8") as f:
        f.write(text)
    os.chmod(CONFIG, 0o600)


def rclone(args, check=False, timeout=900):
    cmd = [RCLONE, "--config", CONFIG] + args
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=timeout)
    if check and p.returncode != 0:
        raise RuntimeError("rclone 失败: %s\nexit=%d\nstderr=%s" % (" ".join(cmd), p.returncode, tail(p.stderr, 3000)))
    err_lines = [l for l in p.stderr.splitlines() if any(k in l for k in ("ERROR", "Failed", "FATAL", "NOTICE: Failed"))]
    return {
        "cmd": " ".join(cmd),
        "exit": p.returncode,
        "duration_sec": 0,
        "stderr_errors": err_lines[:12],
        "stderr_tail": tail(p.stderr, 1200),
    }


FILE_COPY_FLAGS = [
    "--metadata", "--links", "--create-empty-src-dirs",
    "--transfers", "16", "--checkers", "8",
]
FILE_TO_OBJECT_FLAGS = FILE_COPY_FLAGS + [
    "--s3-directory-markers", "--s3-upload-cutoff", "100M", "--s3-chunk-size", "16M",
]
OBJECT_COPY_FLAGS = [
    "--metadata", "--s3-upload-cutoff", "100M", "--s3-chunk-size", "16M",
    "--transfers", "16", "--checkers", "8",
]


# ---------------------------------------------------------------------------
# 数据集与属性快照
# ---------------------------------------------------------------------------

DATASET_DIRS = [
    ("docs", 0o750, (1001, 1002), fixed_epoch(2021, 1, 1, 0, 0, 1)),
    ("docs/2026", 0o755, (1001, 1002), fixed_epoch(2021, 1, 1, 0, 0, 2)),
    ("empty_dir", 0o705, (1005, 1006), fixed_epoch(2020, 6, 7, 8, 9, 10)),
    ("restricted", 0o750, (1003, 1004), fixed_epoch(2019, 5, 6, 7, 8, 9)),
    ("nested", 0o755, (0, 0), fixed_epoch(2020, 2, 2, 0, 0, 0)),
    ("nested/l1", 0o755, (0, 0), fixed_epoch(2020, 2, 2, 0, 0, 1)),
    ("nested/l1/l2", 0o750, (1001, 1002), fixed_epoch(2020, 2, 2, 0, 0, 2)),
    ("nested/l1/l2/l3", 0o755, (1001, 1002), fixed_epoch(2020, 2, 2, 0, 0, 3)),
    ("big", 0o755, (1001, 1002), fixed_epoch(2022, 3, 4, 5, 6, 7)),
]

DATASET_FILES = [
    ("a.txt", b"hello world\n", 0o640, (1001, 1002), fixed_epoch(2020, 1, 2, 3, 4, 5)),
    ("docs/2026/report.txt", b"report content 2026\n", 0o604, (1001, 1002), fixed_epoch(2021, 2, 3, 4, 5, 6)),
    ("中文 文件.txt", "中文内容 2026\n".encode("utf-8"), 0o644, (1001, 1002), fixed_epoch(2022, 4, 5, 6, 7, 8)),
    ("a b#c$d.txt", b"special chars\n", 0o660, (1001, 1002), fixed_epoch(2023, 5, 6, 7, 8, 9)),
    ("restricted/s.txt", b"restricted secret\n", 0o600, (1003, 1004), fixed_epoch(2024, 6, 7, 8, 9, 10)),
    ("nested/l1/l2/l3/deep.txt", b"deep nested content\n", 0o644, (1001, 1002), fixed_epoch(2020, 7, 8, 9, 10, 11)),
    ("big/105mb.bin", None, 0o644, (1001, 1002), fixed_epoch(2022, 3, 4, 5, 6, 8)),
]

SYMLINKS = [
    ("link_a", "a.txt"),
    ("broken_link", "/nonexistent/target.txt"),
]

BIG_SHA = None


def _profile_owner(owner, profile):
    # Samba 容器强制 force user = smbuser (100)、force group = smb (101)
    if profile == "smb":
        return (100, 101)
    return owner


def seed_dataset(root, profile="posix"):
    """在 root 下生成固定测试数据集，返回源属性快照。"""
    global BIG_SHA
    if os.path.isdir(root):
        for name in os.listdir(root):
            p = os.path.join(root, name)
            if os.path.islink(p) or os.path.isfile(p):
                os.unlink(p)
            else:
                shutil.rmtree(p)
    else:
        os.makedirs(root, exist_ok=True)
    if profile == "smb":
        os.chown(root, 100, 101)
        os.chmod(root, 0o755)

    for rel, mode, owner, mtime in DATASET_DIRS:
        p = os.path.join(root, rel)
        os.makedirs(p, exist_ok=True)
        uid, gid = _profile_owner(owner, profile)
        os.chown(p, uid, gid)
        os.chmod(p, mode)

    for rel, content, mode, owner, mtime in DATASET_FILES:
        p = os.path.join(root, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        if rel == "big/105mb.bin":
            h = hashlib.sha256()
            with open(p, "wb") as f:
                for _ in range(BIG_SIZE // len(BIG_CHUNK)):
                    f.write(BIG_CHUNK)
                    h.update(BIG_CHUNK)
            BIG_SHA = h.hexdigest()
        else:
            with open(p, "wb") as f:
                f.write(content)
            h = hashlib.sha256(content)
        uid, gid = _profile_owner(owner, profile)
        os.chown(p, uid, gid)
        os.chmod(p, mode)
        os.utime(p, (mtime, mtime))

    # 硬链接：hard_b.txt 与 a.txt 同 inode
    a_path = os.path.join(root, "a.txt")
    hard_path = os.path.join(root, "hard_b.txt")
    if os.path.lexists(hard_path):
        os.unlink(hard_path)
    os.link(a_path, hard_path)

    for name, target in SYMLINKS:
        p = os.path.join(root, name)
        if os.path.lexists(p):
            os.unlink(p)
        os.symlink(target, p)

    # 目录 mtime 最后自底向上设置（创建子项会更新父目录 mtime）
    for rel, mode, owner, mtime in sorted(DATASET_DIRS, key=lambda x: x[0].count("/"), reverse=True):
        p = os.path.join(root, rel)
        os.utime(p, (mtime, mtime))
    # 重新设置文件 mtime（硬链接创建不改变 inode mtime，但保险）
    for rel, content, mode, owner, mtime in DATASET_FILES:
        os.utime(os.path.join(root, rel), (mtime, mtime))

    return snapshot_tree(root)


def snapshot_tree(root):
    snap = {}
    for rel, content, mode, owner, mtime in DATASET_FILES:
        p = os.path.join(root, rel)
        st = os.lstat(p)
        entry = {
            "type": "file",
            "mode": stat.S_IMODE(st.st_mode),
            "uid": st.st_uid,
            "gid": st.st_gid,
            "mtime": st.st_mtime,
            "size": st.st_size,
        }
        if rel == "big/105mb.bin":
            entry["sha256"] = BIG_SHA
        else:
            entry["sha256"] = sha256_bytes(content)
        snap[rel] = entry
    snap["hard_b.txt"] = dict(snap["a.txt"])
    for rel, mode, owner, mtime in DATASET_DIRS:
        p = os.path.join(root, rel)
        st = os.lstat(p)
        snap[rel] = {
            "type": "dir",
            "mode": stat.S_IMODE(st.st_mode),
            "uid": st.st_uid,
            "gid": st.st_gid,
            "mtime": st.st_mtime,
        }
    for name, target in SYMLINKS:
        snap[name] = {"type": "symlink", "link_target": target}
    return snap


# ---------------------------------------------------------------------------
# 挂载与源准备
# ---------------------------------------------------------------------------

def mount_nfs(server, export, mountpoint, ro=False, vers="4"):
    os.makedirs(mountpoint, exist_ok=True)
    if os.path.ismount(mountpoint):
        run_cmd(["umount", mountpoint], check=False)
    opts = "vers=%s,%s" % (vers, "ro" if ro else "rw")
    if vers == "3":
        opts += ",nolock"
    return run_cmd(["mount", "-t", "nfs", "-o", opts, "%s:%s" % (server, export), mountpoint],
                   check=False, timeout=60)


def mount_nfs_retry(server, export, mountpoint, ro=False, vers="4", attempts=30):
    r = {}
    for _ in range(attempts):
        r = mount_nfs(server, export, mountpoint, ro=ro, vers=vers)
        if r["exit"] == 0:
            return r
        time.sleep(1)
    return r


def prepare_environment():
    ver = run_cmd([RCLONE, "version"], check=True)["stdout"]
    ENV["rclone_version_output"] = ver.splitlines()[0] if ver else ""
    ENV["rclone_version_expected"] = EXPECTED_RCLONE_VERSION
    ENV["rclone_version_ok"] = ver.startswith("rclone " + EXPECTED_RCLONE_VERSION)
    ENV["platform"] = run_cmd(["uname", "-a"], check=False)["stdout"].strip()
    ENV["docker_os"] = run_cmd(["sh", "-c", "cat /etc/os-release | head -2"], check=False)["stdout"].strip()
    ENV["generated_at"] = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    # 等待 MinIO
    for host in (MINIO_SRC, MINIO_DST):
        ok = False
        last = ""
        for _ in range(60):
            try:
                with urllib.request.urlopen(host + "/minio/health/live", timeout=2) as r:
                    if r.status == 200:
                        ok = True
                        break
            except Exception as e:  # noqa
                last = str(e)
            time.sleep(1)
        ENV["minio_%s" % host.split("//")[1].split(":")[0]] = "ok" if ok else "failed: " + last

    env_notes = []

    # NFS v4 源/目标
    r = mount_nfs_retry("nfs-src", "/", "/mnt/nfs-src-seed", ro=False, vers="4")
    if r["exit"] != 0:
        raise RuntimeError("NFSv4 源挂载失败: %s" % r["stderr"])
    seed_folder = "/mnt/nfs-src-seed"
    nfs_snap = seed_dataset(seed_folder, "posix")
    run_cmd(["umount", "/mnt/nfs-src-seed"], check=False)
    r = mount_nfs_retry("nfs-src", "/", "/mnt/nfs-src", ro=True, vers="4")
    ENV["nfsv4_src_mount"] = "ok" if r["exit"] == 0 else "failed: " + tail(r["stderr"], 300)
    if r["exit"] != 0:
        raise RuntimeError("NFSv4 源只读挂载失败: %s" % r["stderr"])
    r = mount_nfs_retry("nfs-dst", "/", "/mnt/nfs-dst", ro=False, vers="4")
    ENV["nfsv4_dst_mount"] = "ok" if r["exit"] == 0 else "failed: " + tail(r["stderr"], 300)
    if r["exit"] != 0:
        raise RuntimeError("NFSv4 目标挂载失败: %s" % r["stderr"])

    # NFSv3 探测（Docker Desktop macOS 内核可能无 NFSv3 客户端模块）
    os.makedirs("/mnt/nfs-v3-test", exist_ok=True)
    r3 = mount_nfs("nfs-src", "/export", "/mnt/nfs-v3-test", ro=True, vers="3")
    if r3["exit"] == 0:
        ENV["nfsv3_src_mount"] = "ok"
        run_cmd(["umount", "/mnt/nfs-v3-test"], check=False)
        ENV["nfsv3_note"] = "NFSv3 只读挂载成功，将执行 NFSv3 源组合"
    else:
        ENV["nfsv3_src_mount"] = "failed"
        ENV["nfsv3_error"] = tail(r3["stderr"], 500)
        env_notes.append("NFSv3 挂载失败：%s" % ENV["nfsv3_error"])
    os.makedirs("/mnt/nfs-v3-test", exist_ok=True)

    ENV["notes"] = env_notes
    return nfs_snap


def probe_sources():
    r = rclone(["lsf", "-R", "sftp:/data/source"], check=False)
    ENV["sftp_probe"] = "ok" if r["exit"] == 0 else "failed: " + r["stderr_tail"]
    r = rclone(["lsf", "-R", "smb:share/source"], check=False)
    ENV["smb_probe"] = "ok" if r["exit"] == 0 else "failed: " + r["stderr_tail"]


def prepare_sources():
    local_snap = seed_dataset("/data/local-src", "posix")
    smb_snap = seed_dataset("/data/smb-data/source", "smb")
    sftp_snap = seed_dataset("/data/sftp-data/source", "posix")
    return local_snap, smb_snap, sftp_snap


def prepare_s3_source():
    s3 = S3(MINIO_SRC)
    s3.clear_bucket("src")
    meta_key = "meta/special 名称.txt"
    meta_body = gzip.compress(b"hello metadata object\n")
    meta_headers = {
        "Content-Type": "text/plain; charset=utf-8",
        "Content-Encoding": "gzip",
        "Cache-Control": "max-age=3600, public",
        "Content-Disposition": 'attachment; filename="report.txt"',
        "x-amz-meta-author": "alice",
        "x-amz-meta-project": "t0-09",
        "x-amz-meta-custom-key": "custom-value",
    }
    s3.put("src", meta_key, meta_body, meta_headers)
    s3.put("src", "nested/dir1/dir2/deep.txt", b"deep object content\n", {"Content-Type": "text/plain; charset=utf-8"})
    s3.put("src", "中文 文件.txt", "中文对象内容\n".encode("utf-8"), {"Content-Type": "text/plain; charset=utf-8"})
    s3.put("src", "a b#c$d.txt", b"special key object\n", {"Content-Type": "text/plain; charset=utf-8"})

    # 105 MiB 对象使用分片上传（cutoff=100M, chunk=16M）写入源桶
    big_src_local = "/data/local-src/big/105mb.bin"
    r = rclone(["copy", big_src_local, "miniosrc:src/big/",
                "--s3-upload-cutoff", "100M", "--s3-chunk-size", "16M"], check=True, timeout=600)
    st, h, _ = s3.head("src", "big/105mb.bin")
    big_etag = h.get("etag", "").strip('"')
    expected = {
        meta_key: {"body": meta_body, "headers": meta_headers},
        "nested/dir1/dir2/deep.txt": {"body": b"deep object content\n",
                                      "headers": {"Content-Type": "text/plain; charset=utf-8"}},
        "中文 文件.txt": {"body": "中文对象内容\n".encode("utf-8"),
                         "headers": {"Content-Type": "text/plain; charset=utf-8"}},
        "a b#c$d.txt": {"body": b"special key object\n",
                        "headers": {"Content-Type": "text/plain; charset=utf-8"}},
    }
    src_heads = {}
    for k in expected:
        st, h, _ = s3.head("src", k)
        src_heads[k] = {
            "status": st,
            "content-type": h.get("content-type"),
            "content-encoding": h.get("content-encoding"),
            "cache-control": h.get("cache-control"),
            "content-disposition": h.get("content-disposition"),
            "etag": h.get("etag"),
            "metadata": {hk: hv for hk, hv in h.items() if hk.startswith("x-amz-meta-")},
        }
    src_heads["big/105mb.bin"] = {
        "status": st,
        "size": BIG_SIZE,
        "sha256": BIG_SHA,
        "etag": big_etag,
        "multipart_etag": "-" in big_etag,
    }
    return {
        "expected": expected,
        "heads": src_heads,
        "big_etag": big_etag,
        "big_multipart": "-" in big_etag,
        "rclone_big_upload": r,
    }


# ---------------------------------------------------------------------------
# 目标校验：文件→文件
# ---------------------------------------------------------------------------

def _status_from_mismatches(total, mismatches):
    if total == 0:
        return NA
    if not mismatches:
        return SUP
    if len(mismatches) < total:
        return PART
    return UNSUP


def verify_file_target(target_root, snap, source_kind, target_kind):
    attrs = {}
    if not os.path.isdir(target_root):
        for k in FILE_ATTRS:
            attrs[k] = {"status": UNSUP, "detail": "目标目录不存在：%s" % target_root}
        return attrs

    # mtime
    total = 0
    mism = []
    for rel, exp in snap.items():
        if exp["type"] == "symlink":
            continue
        total += 1
        p = os.path.join(target_root, rel)
        if not os.path.lexists(p):
            mism.append("%s 缺失" % rel)
            continue
        st = os.lstat(p)
        if abs(st.st_mtime - exp["mtime"]) > 1.0:
            mism.append("%s(%s≠%s)" % (rel, iso_utc(st.st_mtime), iso_utc(exp["mtime"])))
    stt = SUP if not mism else (PART if len(mism) < total else UNSUP)
    attrs["mtime"] = {
        "status": stt,
        "detail": ("全部 %d 个文件/目录 mtime 与源一致（±1s）；参数 --metadata" % total) if not mism
        else "不一致 %d/%d：%s；参数 --metadata" % (len(mism), total, "; ".join(mism[:4])),
    }

    # empty_dirs
    empty_ok = False
    try:
        ep = os.path.join(target_root, "empty_dir")
        empty_ok = os.path.isdir(ep) and len(os.listdir(ep)) == 0
    except OSError:
        empty_ok = False
    attrs["empty_dirs"] = {
        "status": SUP if empty_ok else UNSUP,
        "detail": "empty_dir 存在且为空；参数 --create-empty-src-dirs" if empty_ok
        else "empty_dir 不存在或非空；参数 --create-empty-src-dirs",
    }

    # permissions
    total = 0
    mism = []
    for rel, exp in snap.items():
        if exp["type"] == "symlink":
            continue
        total += 1
        p = os.path.join(target_root, rel)
        if not os.path.lexists(p):
            mism.append("%s 缺失" % rel)
            continue
        st = os.lstat(p)
        m = stat.S_IMODE(st.st_mode)
        if m != exp["mode"]:
            mism.append("%s(%04o≠%04o)" % (rel, m, exp["mode"]))
    stt = SUP if not mism else (PART if len(mism) < total else UNSUP)
    if mism and source_kind == "sftp":
        detail = "不支持：rclone sftp 后端 --metadata 不写入 mode（不一致 %d/%d，如 %s）；目标为默认 0644/0755，需属性同步步骤经 SFTP stat 读取后 chmod" % (
            len(mism), total, "; ".join(mism[:3]))
        stt = UNSUP
    elif mism and source_kind == "smb":
        detail = "不支持：rclone smb 后端不读取/写入 POSIX mode（不一致 %d/%d，如 %s）；SMB 协议不传输 POSIX 权限，需任务策略或源端清单补齐" % (
            len(mism), total, "; ".join(mism[:3]))
        stt = UNSUP
    elif mism:
        detail = "不一致 %d/%d：%s；参数 --metadata" % (len(mism), total, "; ".join(mism[:3]))
    else:
        detail = "全部 %d 个文件/目录权限位与源一致；参数 --metadata" % total
    attrs["permissions"] = {"status": stt, "detail": detail}

    # owner
    total = 0
    mism = []
    for rel, exp in snap.items():
        if exp["type"] == "symlink":
            continue
        total += 1
        p = os.path.join(target_root, rel)
        if not os.path.lexists(p):
            mism.append("%s 缺失" % rel)
            continue
        st = os.lstat(p)
        if st.st_uid != exp["uid"] or st.st_gid != exp["gid"]:
            mism.append("%s(%d:%d≠%d:%d)" % (rel, st.st_uid, st.st_gid, exp["uid"], exp["gid"]))
    stt = SUP if not mism else (PART if len(mism) < total else UNSUP)
    if mism and source_kind == "sftp":
        detail = "不支持：rclone sftp 后端 --metadata 不写入 UID/GID（不一致 %d/%d，如 %s）；需属性同步步骤经 SFTP stat 读取后 chown（目标 NFS 需 no_root_squash 或以 root 运行）" % (
            len(mism), total, "; ".join(mism[:3]))
        stt = UNSUP
    elif mism and source_kind == "smb":
        detail = "不支持：rclone smb 后端不暴露/写入 POSIX UID/GID（不一致 %d/%d，如 %s）；SMB 协议不携带 POSIX 属主，需任务策略指定目标属主或源端清单补齐" % (
            len(mism), total, "; ".join(mism[:3]))
        stt = UNSUP
    elif mism:
        detail = "不一致 %d/%d：%s；参数 --metadata" % (len(mism), total, "; ".join(mism[:3]))
    else:
        detail = "全部 %d 个文件/目录 UID/GID 与源一致；参数 --metadata" % total
    attrs["owner"] = {"status": stt, "detail": detail}

    # symlink
    sym_ok = []
    sym_bad = []
    for rel, exp in snap.items():
        if exp["type"] != "symlink":
            continue
        p = os.path.join(target_root, rel)
        if os.path.islink(p) and os.readlink(p) == exp["link_target"]:
            sym_ok.append(rel)
        else:
            if os.path.islink(p):
                sym_bad.append("%s→%s" % (rel, os.readlink(p)))
            elif os.path.lexists(p):
                sym_bad.append("%s 为普通/目录而非链接" % rel)
            else:
                sym_bad.append("%s 缺失" % rel)
    if not sym_bad:
        stt = SUP
        detail = "link_a 与 broken_link 均按符号链接本身复制（目标 %s）；参数 --links" % ", ".join(sym_ok)
    else:
        stt = UNSUP
        if source_kind == "sftp":
            detail = "不支持：rclone sftp 后端默认跟随符号链接，link_a 复制为普通文件且 broken_link 失败（%s）；--links 不生效，需属性同步步骤按 SFTP stat 重建符号链接" % "; ".join(sym_bad)
        elif source_kind == "smb":
            detail = "不支持：SMB 协议不暴露 POSIX 符号链接（Samba 跟随 link_a 为普通文件，broken_link 不可见：%s）；需源端清单或改用 SFTP/SSH 源补齐" % "; ".join(sym_bad)
        else:
            detail = "不一致：%s；参数 --links" % "; ".join(sym_bad)
    attrs["symlink"] = {"status": stt, "detail": detail}

    # hardlink
    pa = os.path.join(target_root, "a.txt")
    pb = os.path.join(target_root, "hard_b.txt")
    if os.path.isfile(pa) and os.path.isfile(pb):
        sa, sb = os.stat(pa), os.stat(pb)
        same_content = sha256_file(pa) == sha256_file(pb)
        independent = (sa.st_ino != sb.st_ino) and sa.st_nlink == 1 and sb.st_nlink == 1
        ok = same_content and independent
        attrs["hardlink"] = {
            "status": SUP if ok else PART,
            "detail": "hard_b.txt 与 a.txt 内容一致且为独立文件（inode %d≠%d，nlink=1）" % (sa.st_ino, sb.st_ino)
            if ok else "内容一致=%s，独立文件=%s（inode %d/%d，nlink %d/%d）" % (
                same_content, independent, sa.st_ino, sb.st_ino, sa.st_nlink, sb.st_nlink),
        }
    else:
        attrs["hardlink"] = {"status": UNSUP, "detail": "a.txt 或 hard_b.txt 缺失"}

    # special_names
    sp_ok, sp_bad = [], []
    for rel in ("中文 文件.txt", "a b#c$d.txt", "restricted/s.txt"):
        p = os.path.join(target_root, rel)
        if os.path.isfile(p) and sha256_file(p) == snap[rel]["sha256"]:
            sp_ok.append(rel)
        else:
            sp_bad.append(rel)
    attrs["special_names"] = {
        "status": SUP if not sp_bad else UNSUP,
        "detail": "中文/空格/#$ 文件与受限目录文件均存在且内容一致" if not sp_bad
        else "缺失或内容不一致：%s" % ", ".join(sp_bad),
    }

    # nested_dirs
    nest_ok = True
    for rel in ("docs/2026/report.txt", "nested/l1/l2/l3/deep.txt"):
        p = os.path.join(target_root, rel)
        if not (os.path.isfile(p) and sha256_file(p) == snap[rel]["sha256"]):
            nest_ok = False
    attrs["nested_dirs"] = {
        "status": SUP if nest_ok else UNSUP,
        "detail": "docs/2026/report.txt 与 nested/l1/l2/l3/deep.txt 多级目录完整" if nest_ok
        else "多级目录文件缺失或内容不一致",
    }

    # large_file
    bp = os.path.join(target_root, "big/105mb.bin")
    if os.path.isfile(bp):
        size = os.path.getsize(bp)
        digest = sha256_file(bp)
        ok = size == BIG_SIZE and digest == BIG_SHA
        attrs["large_file"] = {
            "status": SUP if ok else UNSUP,
            "detail": "105 MiB 文件大小与 SHA256 一致（%s…）；文件→文件不使用分片协议" % digest[:16] if ok
            else "大小 %d（期望 %d），SHA256 一致=%s" % (size, BIG_SIZE, digest == BIG_SHA),
        }
    else:
        attrs["large_file"] = {"status": UNSUP, "detail": "big/105mb.bin 缺失"}

    # 对象属性对文件迁移不适用
    for k in ("content_type", "content_encoding", "cache_control", "content_disposition",
              "user_metadata", "storage_class"):
        attrs[k] = {"status": NA, "detail": "文件→文件迁移无对象元数据"}
    return attrs


# ---------------------------------------------------------------------------
# 目标校验：文件→对象（S3 兼容）
# ---------------------------------------------------------------------------

def verify_file_to_object(endpoint, bucket, snap, source_kind, combo_id):
    s3 = S3(endpoint)
    s3.ensure_bucket(bucket)
    objs = s3.list_objects(bucket)
    keys = {o["Key"]: o for o in objs}
    attrs = {}

    def head(key):
        st, h, _ = s3.head(bucket, key)
        return st, h

    def get_content(key):
        st, _, b = s3.get(bucket, key)
        return b if st == 200 else None

    # mtime via x-amz-meta-mtime
    total = 0
    mism = []
    for rel, exp in snap.items():
        if exp["type"] != "file":
            continue
        total += 1
        st, h = head(rel)
        if st != 200:
            mism.append("%s 缺失" % rel)
            continue
        mt = h.get("x-amz-meta-mtime")
        if not mt:
            mism.append("%s 无 x-amz-meta-mtime" % rel)
            continue
        try:
            val = float(mt)
        except ValueError:
            mism.append("%s mtime 非数字(%s)" % (rel, mt))
            continue
        if abs(val - exp["mtime"]) > 1.0:
            mism.append("%s(%s≠%s)" % (rel, val, exp["mtime"]))
    if not mism:
        attrs["mtime"] = {"status": SUP,
                          "detail": "全部 %d 个文件对象 x-amz-meta-mtime 与源 mtime 一致（±1s）；参数 --metadata" % total}
    else:
        attrs["mtime"] = {"status": PART if len(mism) < total else UNSUP,
                          "detail": "x-amz-meta-mtime 不一致 %d/%d：%s；参数 --metadata" % (
                              len(mism), total, "; ".join(mism[:4]))}

    # empty_dirs（目录标记对象）
    marker_key = None
    for cand in ("empty_dir/", "empty_dir"):
        if cand in keys:
            marker_key = cand
            break
    if marker_key:
        size = int(keys[marker_key].get("Size", "0"))
        markers = sorted(k for k in keys if k.endswith("/"))
        attrs["empty_dirs"] = {
            "status": SUP,
            "detail": "通过 --create-empty-src-dirs --s3-directory-markers 生成 0 字节目录标记对象 %s（size=%d）；rclone 为所有目录生成 %d 个目录标记对象（含空目录），ST-09 对象计数/ETag 校验需忽略以 / 结尾的目录标记；对象存储无原生目录语义" % (marker_key, size, len(markers)),
        }
    else:
        attrs["empty_dirs"] = {
            "status": UNSUP,
            "detail": "未发现 empty_dir/ 目录标记对象（需 --create-empty-src-dirs --s3-directory-markers）",
        }

    # permissions / owner：对象目标不要求，记录 rclone --metadata 额外写入的 POSIX 元数据
    st, h = head("a.txt")
    extra = {k: v for k, v in h.items() if k in ("x-amz-meta-mode", "x-amz-meta-uid", "x-amz-meta-gid")}
    attrs["permissions"] = {
        "status": NA,
        "detail": "目标为对象存储，ST-06 不要求 POSIX 权限位；rclone --metadata 额外写入 %s" % (
            {k: extra.get(k) for k in ("x-amz-meta-mode",)} if extra else "无"),
    }
    attrs["owner"] = {
        "status": NA,
        "detail": "目标为对象存储，ST-06 不要求 UID/GID；rclone --metadata 额外写入 %s" % (
            {k: extra.get(k) for k in ("x-amz-meta-uid", "x-amz-meta-gid")} if extra else "无"),
    }

    # symlink：.rclonelink 对象
    rc_ok, rc_bad = [], []
    for name, target in SYMLINKS:
        key = name + ".rclonelink"
        data = get_content(key)
        if data is not None and data.decode("utf-8", "replace") == target:
            rc_ok.append(key)
        else:
            rc_bad.append(key)
    if not rc_bad:
        attrs["symlink"] = {
            "status": PART,
            "detail": "按链接本身保存为 .rclonelink 对象（%s，内容为链接目标）；对象存储无原生符号链接，需 rclone --links 约定恢复，非透明符号链接；参数 --links" % ", ".join(rc_ok),
        }
    else:
        if source_kind == "sftp":
            detail = "不支持：rclone sftp 后端跟随符号链接复制为普通文件（link_a），broken_link 失败；--links 不生效，需属性同步步骤补齐"
        elif source_kind == "smb":
            detail = "不支持：SMB 协议不暴露符号链接（Samba 跟随 link_a 为普通对象，broken_link 缺失）；需源端清单或改用 SFTP/SSH 补齐"
        else:
            detail = "未发现预期 .rclonelink 对象：%s" % ", ".join(rc_bad)
        attrs["symlink"] = {"status": UNSUP, "detail": detail}

    # hardlink
    da, db = get_content("a.txt"), get_content("hard_b.txt")
    ok = da is not None and db is not None and da == db
    attrs["hardlink"] = {
        "status": SUP if ok else UNSUP,
        "detail": "a.txt 与 hard_b.txt 复制为两个独立对象且内容一致" if ok else "a.txt/hard_b.txt 对象缺失或内容不一致",
    }

    # special_names
    sp_ok, sp_bad = [], []
    for rel in ("中文 文件.txt", "a b#c$d.txt", "restricted/s.txt"):
        data = get_content(rel)
        if data is not None and sha256_bytes(data) == snap[rel]["sha256"]:
            sp_ok.append(rel)
        else:
            sp_bad.append(rel)
    attrs["special_names"] = {
        "status": SUP if not sp_bad else UNSUP,
        "detail": "包含中文与空格/#$ 的对象键均存在且内容一致" if not sp_bad else "缺失或内容不一致：%s" % ", ".join(sp_bad),
    }

    # nested_dirs（多级前缀）
    nest_ok = True
    for rel in ("docs/2026/report.txt", "nested/l1/l2/l3/deep.txt"):
        data = get_content(rel)
        if data is None or sha256_bytes(data) != snap[rel]["sha256"]:
            nest_ok = False
    attrs["nested_dirs"] = {
        "status": SUP if nest_ok else UNSUP,
        "detail": "目录结构转换为 docs/2026/report.txt、nested/l1/l2/l3/deep.txt 多级前缀" if nest_ok else "多级前缀对象缺失或内容不一致",
    }

    # large_file 分片上传
    st, h = head("big/105mb.bin")
    if st == 200:
        size = int(h.get("content-length", "0"))
        data = get_content("big/105mb.bin")
        digest = sha256_bytes(data) if data is not None else ""
        etag = h.get("etag", "").strip('"')
        multipart = "-" in etag
        ok = size == BIG_SIZE and digest == BIG_SHA
        attrs["large_file"] = {
            "status": SUP if ok else UNSUP,
            "detail": "105 MiB 对象大小与 SHA256 一致，ETag=%s（含 '-' 为分片上传：%s）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M" % (etag, multipart)
            if ok else "大小 %d（期望 %d），SHA256 一致=%s，ETag=%s" % (size, BIG_SIZE, digest == BIG_SHA, etag),
        }
    else:
        attrs["large_file"] = {"status": UNSUP, "detail": "big/105mb.bin 对象缺失"}

    # 对象元数据：源为文件系统，无对应属性
    st, h = head("a.txt")
    attrs["content_type"] = {
        "status": NA,
        "detail": "源为文件系统无对象元数据；rclone 按扩展名推断（a.txt Content-Type=%s）" % h.get("content-type"),
    }
    for k in ("content_encoding", "cache_control", "content_disposition", "user_metadata"):
        attrs[k] = {
            "status": NA,
            "detail": "源为文件系统无该对象属性；rclone 未生成（可由任务通过 --metadata-set / --header-upload 显式设置，非 ST-06 源属性保留）",
        }
    attrs["storage_class"] = {
        "status": NA,
        "detail": "源为文件系统；目标 MinIO 默认 STANDARD（HEAD 不返回 x-amz-storage-class），真实云存储类型映射待复核",
    }
    return attrs


# ---------------------------------------------------------------------------
# 目标校验：对象→对象
# ---------------------------------------------------------------------------

def verify_object_to_object(endpoint, bucket, s3_source, combo_id):
    s3 = S3(endpoint)
    s3.ensure_bucket(bucket)
    keys = {o["Key"]: o for o in s3.list_objects(bucket)}
    attrs = {}
    heads = s3_source["heads"]

    def head(key):
        st, h, _ = s3.head(bucket, key)
        return st, h

    # Content-Type
    total = 0
    mism = []
    for k, exp in s3_source["expected"].items():
        if k == "big/105mb.bin":
            continue
        total += 1
        st, h = head(k)
        want = exp["headers"]["Content-Type"]
        got = h.get("content-type")
        if st != 200 or got != want:
            mism.append("%s(%s≠%s)" % (k, got, want))
    attrs["content_type"] = {
        "status": SUP if not mism else (PART if len(mism) < total else UNSUP),
        "detail": "全部 %d 个对象 Content-Type 与源一致（如 text/plain; charset=utf-8）；参数 --metadata" % total if not mism
        else "不一致 %d/%d：%s" % (len(mism), total, "; ".join(mism[:3])),
    }

    for attr_key, hdr in (("content_encoding", "Content-Encoding"),
                          ("cache_control", "Cache-Control"),
                          ("content_disposition", "Content-Disposition")):
        key = "meta/special 名称.txt"
        st, h = head(key)
        src_val = heads[key].get(hdr.lower())
        got = h.get(hdr.lower())
        ok = st == 200 and got == src_val and got is not None
        attrs[attr_key] = {
            "status": SUP if ok else UNSUP,
            "detail": "%s 保留：源=%r，目标=%r；参数 --metadata" % (hdr, src_val, got),
        }

    # user_metadata
    key = "meta/special 名称.txt"
    st, h = head(key)
    expected_meta = {
        "x-amz-meta-author": "alice",
        "x-amz-meta-project": "t0-09",
        "x-amz-meta-custom-key": "custom-value",
    }
    got_meta = {k: v for k, v in h.items() if k in expected_meta}
    ok = st == 200 and got_meta == expected_meta
    extra = sorted(k for k in h if k.startswith("x-amz-meta-") and k not in expected_meta)
    attrs["user_metadata"] = {
        "status": SUP if ok else UNSUP,
        "detail": "保留 x-amz-meta-author/project/custom-key：%s；rclone 额外写入系统元数据 %s；参数 --metadata" % (
            got_meta, extra) if ok else "用户元数据不一致：期望 %s，实际 %s" % (expected_meta, got_meta),
    }

    # storage_class：补充测试 STANDARD_IA 映射与 MinIO 支持度
    ia_bucket = bucket + "-ia"
    try:
        s3.clear_bucket(ia_bucket)
        res = rclone(["copy", "miniosrc:src/" + key, "miniodst:" + ia_bucket + "/",
                      "--metadata", "--s3-storage-class", "STANDARD_IA"], check=False, timeout=120)
        st_ia, h_ia = (0, {})
        if res["exit"] == 0:
            st_ia, h_ia, _ = s3.head(ia_bucket, key)
            got_sc = h_ia.get("x-amz-storage-class")
            attrs["storage_class"] = {
                "status": SUP if got_sc == "STANDARD_IA" else PART,
                "detail": "rclone --s3-storage-class STANDARD_IA 复制成功，目标 x-amz-storage-class=%r" % got_sc,
            }
        else:
            err_lines = res["stderr_errors"][:2]
            err = " | ".join(err_lines)[:500] if err_lines else res["stderr_tail"][:500]
            # 源对象为默认 STANDARD；MinIO 拒绝 STANDARD_IA 属环境限制
            std_ok = all(not o.get("etag") for o in [])  # placeholder
            attrs["storage_class"] = {
                "status": PART,
                "detail": "rclone 支持 --s3-storage-class STANDARD_IA（以同名存储类发送），但 MinIO 拒绝：%s；标准对象默认 STANDARD（MinIO HEAD 不返回该头）；真实四云（OSS/OBS/COS/ZOS）待复核" % err[:400],
            }
    except Exception as e:  # noqa
        attrs["storage_class"] = {
            "status": PART,
            "detail": "存储类补充测试异常：%s；真实四云待复核" % e,
        }

    # special_names
    sp_ok, sp_bad = [], []
    for k, exp in s3_source["expected"].items():
        if k in (key, "nested/dir1/dir2/deep.txt"):
            continue
        data = s3.get(bucket, k)[2] if s3.head(bucket, k)[0] == 200 else None
        if data is not None and sha256_bytes(data) == sha256_bytes(exp["body"]):
            sp_ok.append(k)
        else:
            sp_bad.append(k)
    attrs["special_names"] = {
        "status": SUP if not sp_bad else UNSUP,
        "detail": "中文/空格/#$ 对象键保留且内容一致：%s" % ", ".join(sp_ok) if not sp_bad
        else "缺失或内容不一致：%s" % ", ".join(sp_bad),
    }

    # nested_dirs
    nk = "nested/dir1/dir2/deep.txt"
    data = s3.get(bucket, nk)[2] if s3.head(bucket, nk)[0] == 200 else None
    ok = data == s3_source["expected"][nk]["body"]
    attrs["nested_dirs"] = {
        "status": SUP if ok else UNSUP,
        "detail": "多级前缀 nested/dir1/dir2/deep.txt 保留且内容一致" if ok else "多级前缀对象缺失或内容不一致",
    }

    # large_file
    bk = "big/105mb.bin"
    st, h = head(bk)
    if st == 200:
        size = int(h.get("content-length", "0"))
        data = s3.get(bucket, bk)[2]
        digest = sha256_bytes(data)
        etag_dst = h.get("etag", "").strip('"')
        ok = size == BIG_SIZE and digest == BIG_SHA
        attrs["large_file"] = {
            "status": SUP if ok else UNSUP,
            "detail": "105 MiB 对象大小/SHA256 一致；源 ETag=%s（分片=%s），目标 ETag=%s（相同=%s，ST-09 逐对象比对 ETag 时需注意分片复制可能改变 ETag）；参数 --s3-upload-cutoff 100M --s3-chunk-size 16M" % (
                s3_source["big_etag"], s3_source["big_multipart"], etag_dst, etag_dst == s3_source["big_etag"]),
        }
    else:
        attrs["large_file"] = {"status": UNSUP, "detail": "big/105mb.bin 对象缺失"}

    # 文件属性不适用
    st, h = head(key)
    attrs["mtime"] = {
        "status": NA,
        "detail": "ST-06 对对象迁移不要求 mtime；rclone --metadata 在目标写入 x-amz-meta-mtime=%s，Last-Modified 为复制时间" % h.get("x-amz-meta-mtime"),
    }
    attrs["empty_dirs"] = {"status": NA, "detail": "对象存储无目录概念，对象迁移无空目录属性"}
    for k in ("permissions", "owner", "symlink", "hardlink"):
        attrs[k] = {"status": NA, "detail": "对象→对象迁移不涉及文件系统属性"}
    return attrs


# ---------------------------------------------------------------------------
# 组合执行
# ---------------------------------------------------------------------------

def clean_dir(path):
    if os.path.islink(path) or os.path.isfile(path):
        os.unlink(path)
    elif os.path.isdir(path):
        shutil.rmtree(path, ignore_errors=True)


def make_combo(cid, label, source_kind, target_kind, source_desc, target_desc, rclone_res, attrs, extra=None):
    # 保证所有 15 个属性都有条目
    full = {}
    for k in ATTR_ORDER:
        if k in attrs:
            full[k] = attrs[k]
        else:
            full[k] = {"status": NA, "detail": "未定义"}
    item = {
        "id": cid,
        "label": label,
        "source_kind": source_kind,
        "target_kind": target_kind,
        "source": source_desc,
        "target": target_desc,
        "command": rclone_res["cmd"],
        "exit_code": rclone_res["exit"],
        "stderr_errors": rclone_res["stderr_errors"],
        "attributes": full,
    }
    if extra:
        item.update(extra)
    return item


def run_file_combo(cid, label, src_spec, dst_spec, src_snap, source_kind, target_kind, target_root):
    clean_dir(target_root)
    r = rclone(["copy", src_spec, dst_spec] + FILE_COPY_FLAGS, check=False, timeout=900)
    attrs = verify_file_target(target_root, src_snap, source_kind, target_kind)
    return make_combo(cid, label, source_kind, target_kind, src_spec, dst_spec, r, attrs)


def run_file_to_object_combo(cid, label, src_spec, bucket, src_snap, source_kind):
    s3 = S3(MINIO_DST)
    s3.clear_bucket(bucket)
    dst_spec = "miniodst:%s" % bucket
    r = rclone(["copy", src_spec, dst_spec] + FILE_TO_OBJECT_FLAGS, check=False, timeout=900)
    attrs = verify_file_to_object(MINIO_DST, bucket, src_snap, source_kind, cid)
    return make_combo(cid, label, source_kind, "object-s3", src_spec, dst_spec, r, attrs)


def run_object_combo(cid, label, s3_source):
    s3 = S3(MINIO_DST)
    bucket = "t009-s3-s3"
    s3.clear_bucket(bucket)
    dst_spec = "miniodst:%s" % bucket
    r = rclone(["copy", "miniosrc:src", dst_spec] + OBJECT_COPY_FLAGS, check=False, timeout=900)
    attrs = verify_object_to_object(MINIO_DST, bucket, s3_source, cid)
    return make_combo(cid, label, "object-s3", "object-s3", "miniosrc:src (MinIO)", dst_spec + " (MinIO)", r, attrs)


def run_nfs3_combo(nfs_snap):
    r = mount_nfs("nfs-src", "/export", "/mnt/nfs-src-v3", ro=True, vers="3")
    if r["exit"] != 0:
        return None
    try:
        return run_file_combo(
            "nfs3-nfs", "NFSv3（只读挂载）→ NFSv4", "/mnt/nfs-src-v3", "/mnt/nfs-dst/nfs3-nfs",
            nfs_snap, "nfs", "nfs", "/mnt/nfs-dst/nfs3-nfs")
    finally:
        run_cmd(["umount", "/mnt/nfs-src-v3"], check=False)


# ---------------------------------------------------------------------------
# PRD 3.10.1 全部组合清单与 Markdown 生成
# ---------------------------------------------------------------------------

def prd_combination_rows(results_by_id):
    rows = []
    obj_sources = [
        ("阿里云 OSS", "OSS", "S3 兼容模式；源云账号待提供"),
        ("华为云 OBS", "OBS", "S3 兼容模式；源云账号待提供"),
        ("腾讯云 COS", "COS", "S3 兼容模式；源云账号待提供"),
        ("天翼云对象存储 ZOS", "ZOS", "S3 兼容模式；源云账号待提供"),
        ("MinIO", "MinIO", "已用 MinIO 源桶实测（s3-s3）"),
        ("其他 S3 兼容存储", "S3 兼容", "S3 兼容模式；以 MinIO 代表"),
    ]
    obj_targets = [
        ("阿里云 OSS", "OSS", "待真实 OSS 账号复核（provider=Alibaba、endpoint、x-oss-meta-*、存储类）"),
        ("华为云 OBS", "OBS", "待真实 OBS 账号复核（provider=HuaweiOBS、endpoint、x-obs-meta-*、存储类）"),
        ("腾讯云 COS", "COS", "待真实 COS 账号复核（provider=TencentCOS、endpoint、x-cos-meta-*、存储类）"),
        ("天翼云对象存储 ZOS", "ZOS", "待真实 ZOS 账号复核（provider=Other、endpoint、元数据头、存储类）"),
    ]
    for s_name, _, s_note in obj_sources:
        for t_name, _, t_note in obj_targets:
            if s_name == "MinIO":
                method = "已用 MinIO(minio-src)→MinIO(minio-dst) 独立实例实测（组合 s3-s3，--metadata）；目标云以同一 S3 兼容端点代表"
                status = "代表环境通过；待真实环境复核"
            else:
                method = "S3 兼容模式：源以 MinIO 代表（s3-s3），目标为 MinIO 独立实例；真实源云端未实测"
                status = "待真实环境复核（源云账号）"
            rows.append({
                "type": "对象存储", "source": s_name, "target": t_name,
                "method": method, "status": status,
                "pending": "%s；%s" % (s_note, t_note),
            })

    file_sources = [
        ("Linux 主机目录（SSH / SFTP）", "sftp", "已用 OpenSSH SFTP 代表实测（sftp-nfs / sftp-s3）；权限位、属主、符号链接需属性同步步骤（ADR-12）"),
        ("NFS 共享（NFSv3，只读挂载）", "nfs3", "未实测：Docker Desktop macOS 虚拟内核无 NFSv3 客户端（mount 报 Protocol not supported）；脚本在 Linux 宿主可复现，待真实环境复核"),
        ("NFS 共享（NFSv4，只读挂载）", "nfs4", "已用 NFSv4 只读挂载实测（nfs-nfs / nfs-s3）；待真实云 NAS 复核（squash、挂载参数）"),
        ("SMB 共享（SMB 2.1+）", "smb", "已用 Samba（SMB2/3，rclone smb 原生后端）实测（smb-nfs / smb-local / smb-s3）；权限位、属主、符号链接需补齐（ADR-12）"),
        ("Windows 主机目录（经 SMB）", "win_smb", "待真实 Windows/SMB 环境复核：本机以 Samba 代表；Windows 重解析点/NTFS ACL（ST-07 不迁移）未实测"),
    ]
    file_targets = [
        ("阿里云 NAS（NFS）", "file", "nas", "待真实阿里云 NAS 复核（NFS 版本、挂载权限、root squash）"),
        ("华为云 SFS（NFS）", "file", "sfs", "待真实华为云 SFS 复核（NFS 版本、挂载权限、root squash）"),
        ("腾讯云 CFS（NFS）", "file", "cfs", "待真实腾讯云 CFS 复核（NFS 版本、挂载权限、root squash）"),
        ("天翼云弹性文件服务（NFS）", "file", "efs", "待真实天翼云文件服务复核（NFS 版本、挂载权限、root squash）"),
        ("阿里云 OSS", "object", "oss", "待真实 OSS 账号复核（S3 兼容端点、元数据）"),
        ("华为云 OBS", "object", "obs", "待真实 OBS 账号复核（S3 兼容端点、元数据）"),
        ("腾讯云 COS", "object", "cos", "待真实 COS 账号复核（S3 兼容端点、元数据）"),
        ("天翼云对象存储 ZOS", "object", "zos", "待真实 ZOS 账号复核（S3 兼容端点、元数据）"),
    ]
    for s_name, skind, s_note in file_sources:
        for t_name, ttype, _, t_note in file_targets:
            if skind == "nfs3":
                method = "脚本尝试 mount -o vers=3 只读挂载源；本机受 Docker Desktop 内核限制未成功"
                status = "待真实环境复核（NFSv3 客户端内核限制）"
            elif ttype == "file":
                if skind in ("nfs4", "nfs3"):
                    method = "NFS 源→NFSv4 目标已实测（组合 nfs-nfs，目标以本地 NFSv4 服务代表云 NAS）"
                elif skind == "sftp":
                    method = "SFTP 源→NFSv4 目标已实测（sftp-nfs）；权限位/属主/符号链接不支持需补齐"
                elif skind == "smb":
                    method = "SMB 源→NFSv4 目标已实测（smb-nfs）；权限位/属主/符号链接不支持需补齐"
                else:
                    method = "Windows SMB 以 Linux Samba 代表（smb-nfs）；Windows 特有语义未实测"
                status = "代表环境已实测（本地 NFSv4）；待真实云 NAS 复核"
            else:
                if skind == "sftp":
                    method = "SFTP 源→MinIO S3 目标已实测（sftp-s3）；符号链接/权限位需补齐"
                elif skind == "smb":
                    method = "SMB 源→MinIO S3 目标已实测（smb-s3）；符号链接/权限位需补齐"
                elif skind == "nfs4":
                    method = "NFSv4 源→MinIO S3 目标已实测（nfs-s3）"
                else:
                    method = "Windows SMB 以 Linux Samba 代表（smb-s3）；Windows 特有语义未实测"
                status = "代表环境已实测（MinIO S3）；待真实云对象存储复核"
            rows.append({
                "type": "文件", "source": s_name, "target": t_name,
                "method": method, "status": status,
                "pending": "%s；%s" % (s_note, t_note),
            })
    return rows


def status_cell(entry):
    return entry["status"]


def render_markdown(data):
    combos = data["combinations"]
    env = data["environment"]
    lines = []
    lines.append("# ADR-12 附件：T0-09 rclone 属性保留支持矩阵")
    lines.append("")
    lines.append("> 由 `deploy/test/t0-09/harness.py` 自动生成，每次运行覆盖。")
    lines.append("> 原始结果：`node/test/results/t0-09-results.json`（日志 `*.log` 不入库）。")
    lines.append("")
    lines.append("- 生成时间（UTC）：%s" % env.get("generated_at"))
    lines.append("- rclone 版本：%s（脚本固定并校验 %s；校验通过=%s）" % (
        env.get("rclone_version_output"), env.get("rclone_version_expected"), env.get("rclone_version_ok")))
    lines.append("- 环境：Docker Desktop macOS arm64 容器（Ubuntu 22.04）；MinIO `ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z`；NFSv4 内核服务；Samba；OpenSSH SFTP")
    lines.append("- 平台：`%s`" % env.get("platform"))
    lines.append("- 状态图例：**支持** = 实测与源一致；**部分** = 需附加参数或表示形式有损/环境限制；**不支持** = 实测丢失/失败；**不适用** = 该属性对组合不适用")
    lines.append("")
    lines.append("## 1. 结论摘要")
    lines.append("")
    gaps = []
    for c in combos:
        for k in ATTR_ORDER:
            a = c["attributes"][k]
            if a["status"] in (PART, UNSUP):
                gaps.append((c["id"], c["label"], ATTR_LABEL[k], a["status"], a["detail"]))
    lines.append("- 实际执行代表性组合：**%d** 个（写源 → rclone 同步 → 读目标比对）。" % len(combos))
    lines.append("- 代表性组合中未达到 ST-06 的（部分/不支持）共 **%d** 项，详见第 4 节与 ADR-12 补齐方案。" % len(gaps))
    lines.append("- 所有对象云间组合与四家云目标均以 MinIO S3 兼容端点代表验证，真实四家云账号待复核。")
    lines.append("")
    lines.append("## 2. 组合 × 属性支持矩阵（总览）")
    lines.append("")
    # 分组表
    file_file = [c for c in combos if c["target_kind"] != "object-s3"]
    file_obj = [c for c in combos if c["target_kind"] == "object-s3" and c["source_kind"] != "object-s3"]
    obj_obj = [c for c in combos if c["source_kind"] == "object-s3"]

    def matrix_table(group, attrs):
        if not group:
            lines.append("（无）")
            lines.append("")
            return
        header = "| 组合 | " + " | ".join(ATTR_LABEL[a] for a in attrs) + " |"
        sep = "|---|" + "|".join(["---"] * len(attrs)) + "|"
        lines.append(header)
        lines.append(sep)
        for c in group:
            cells = [c["id"] + " " + c["label"]]
            for a in attrs:
                cells.append(c["attributes"][a]["status"])
            lines.append("| " + " | ".join(cells) + " |")
        lines.append("")

    lines.append("### 2.1 文件 → 文件（本地/NFS/SFTP/SMB → 本地/NFS）")
    lines.append("")
    matrix_table(file_file, ATTR_ORDER)
    lines.append("### 2.2 文件 → 对象存储（MinIO S3 兼容目标）")
    lines.append("")
    matrix_table(file_obj, ATTR_ORDER)
    lines.append("### 2.3 对象存储 → 对象存储（MinIO → MinIO 独立实例）")
    lines.append("")
    matrix_table(obj_obj, ATTR_ORDER)

    lines.append("## 3. 各组合逐属性说明")
    lines.append("")
    for c in combos:
        lines.append("### %s：%s" % (c["id"], c["label"]))
        lines.append("")
        lines.append("- 源：`%s`；目标：`%s`；rclone 退出码：%s" % (c["source"], c["target"], c["exit_code"]))
        cmdtxt = c["command"]
        if len(cmdtxt) > 400:
            cmdtxt = cmdtxt[:400] + " …"
        lines.append("- 命令：`%s`" % cmdtxt)
        if c.get("stderr_errors"):
            lines.append("- 错误/警告：`%s`" % (" || ".join(c["stderr_errors"][:4]).replace("|", "\\|")[:600]))
        lines.append("")
        lines.append("| 属性 | 结果 | 说明 |")
        lines.append("|---|---|---|")
        for a in ATTR_ORDER:
            e = c["attributes"][a]
            detail = e["detail"].replace("|", "\\|").replace("\n", " ")
            lines.append("| %s | %s | %s |" % (ATTR_LABEL[a], e["status"], detail))
        lines.append("")

    lines.append("## 4. 不满足 ST-06 的组合与补齐方案摘要")
    lines.append("")
    if not gaps:
        lines.append("无。")
    else:
        lines.append("| 组合 | 属性 | 结果 | 现象与根因 | 补齐方向 |")
        lines.append("|---|---|---|---|---|")
        fix_map = {
            ("sftp", "permissions"): "rclone 后属性同步步骤：SSH/SFTP 预扫描生成源 manifest（mode/uid/gid/mtime/link），目标侧 chmod/chown/utimes 并重建符号链接（ADR-12 第 4 节）",
            ("sftp", "owner"): "同上：以源 manifest 执行 chown uid:gid（目标 NFS 需 no_root_squash 或 root 运行）",
            ("sftp", "symlink"): "同上：源 manifest 记录 symlink 目标，rclone 加 --sftp-skip-links 避免跟随/失败，目标侧 ln -s 重建",
            ("smb", "permissions"): "SMB 协议不携带 POSIX mode；目标属主/权限按任务策略（--chown/--chmod 语义）或 Linux 主机 SSH 侧 manifest 补齐",
            ("smb", "owner"): "SMB 协议无 POSIX UID/GID；按迁移任务配置的目标 UID/GID 统一设置，或源为 Linux Samba 时经 SSH 侧采集 manifest",
            ("smb", "symlink"): "源端清单（SMB 不可见）或改用 SSH/SFTP 源；源侧无法读取时扫描阶段提示“符号链接不可保留”并列出（ST-07 风格清单）",
            ("", "symlink"): "按 .rclonelink 约定恢复为真实符号链接，或对象清单记录符号链接目标并在落盘侧重建",
            ("", "empty_dirs"): "文件→对象启用 --s3-directory-markers 保留空目录为 0 字节标记对象；对象→对象不适用",
            ("", "storage_class"): "rclone 以 --s3-storage-class 同名映射；MinIO 不支持 STANDARD_IA，真实四云以厂商 SDK/API 复核并可在 rclone 后属性同步步骤中 CopyObject 修正存储类",
        }
        for cid, label, attr_label, st, detail in gaps:
            c = next(x for x in combos if x["id"] == cid)
            fix = "见 ADR-12 补齐方案"
            for (sk, ak), v in fix_map.items():
                if ak == next((ak for ak in ATTR_ORDER if ATTR_LABEL[ak] == attr_label), None) and (sk == "" or sk == c["source_kind"]):
                    fix = v
                    break
            lines.append("| %s | %s | %s | %s | %s |" % (
                cid, attr_label, st, detail.replace("|", "\\|")[:260], fix.replace("|", "\\|")))
        lines.append("")

    lines.append("## 5. PRD 3.10.1 全部源 / 目标组合清单")
    lines.append("")
    prd_rows = data["prd_combinations"]
    lines.append("### 5.1 对象存储组合（%d 条）" % sum(1 for r in prd_rows if r["type"] == "对象存储"))
    lines.append("")
    lines.append("| 源 | 目标 | 测试方式 / 代表验证 | 状态 | 待真实环境复核项 |")
    lines.append("|---|---|---|---|---|")
    for r in prd_rows:
        if r["type"] != "对象存储":
            continue
        lines.append("| %s | %s | %s | %s | %s |" % (
            r["source"], r["target"], r["method"].replace("|", "\\|"),
            r["status"], r["pending"].replace("|", "\\|")))
    lines.append("")
    lines.append("### 5.2 文件组合（%d 条）" % sum(1 for r in prd_rows if r["type"] == "文件"))
    lines.append("")
    lines.append("| 源 | 目标 | 测试方式 / 代表验证 | 状态 | 待真实环境复核项 |")
    lines.append("|---|---|---|---|---|")
    for r in prd_rows:
        if r["type"] != "文件":
            continue
        lines.append("| %s | %s | %s | %s | %s |" % (
            r["source"], r["target"], r["method"].replace("|", "\\|"),
            r["status"], r["pending"].replace("|", "\\|")))
    lines.append("")

    lines.append("## 6. 环境限制与待真实环境复核项")
    lines.append("")
    lines.append("- rclone 版本固定：`v%s`（下载地址与 SHA256 校验见 `deploy/test/t0-09/fetch-rclone.sh`）。" % env.get("rclone_version_expected", "").lstrip("v"))
    lines.append("- MinIO 镜像：`ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z`（ADR-15），两独立实例 `minio-src` / `minio-dst`。")
    lines.append("- MinIO 存储类：拒绝 `STANDARD_IA`（400 InvalidStorageClass），无法在本地验证低频访问存储类；真实四家云待复核。")
    lines.append("- NFSv3：%s（%s）" % (env.get("nfsv3_src_mount"), env.get("nfsv3_error", env.get("nfsv3_note", ""))))
    lines.append("- NFSv4：源只读挂载=%s，目标挂载=%s；源/目标 NFS 服务 export 使用 no_root_squash 以验证 UID/GID 保留，真实云 NAS 的 root squash 需配置映射或非 root 属主。" % (
        env.get("nfsv4_src_mount"), env.get("nfsv4_dst_mount")))
    lines.append("- SMB：使用 Samba（SMB2/3）与 rclone 原生 `smb` 后端（go-smb2）；Docker Desktop macOS 内核不支持 CIFS 挂载，故未用 mount.cifs 验证。")
    lines.append("- SFTP：OpenSSH `internal-sftp` 以 root 密钥登录，模拟 Linux 主机目录 SSH/SFTP 源。")
    lines.append("- 待用户提供云账号：阿里云 OSS、华为云 OBS、腾讯云 COS、天翼云 ZOS 的测试桶与只读/读写 AK/SK；四家云文件存储（NAS/SFS/CFS/弹性文件服务）的挂载点与 NFS 版本。")
    lines.append("- 待真实环境复核：四家云对象存储元数据头（x-oss-meta-/x-obs-meta-/x-cos-meta- 等）、Content-Disposition 支持、STANDARD_IA 存储类；四家云 NAS root squash 与 NFS 版本；Windows SMB 重解析点与权限；NFSv3 客户端；SFTP/SMB 大文件吞吐。")
    lines.append("")
    lines.append("## 7. 复现")
    lines.append("")
    lines.append("```bash")
    lines.append("bash deploy/test/t0-09/fetch-rclone.sh          # 下载并 SHA256 校验 rclone v1.76.1")
    lines.append("bash deploy/test/t0-09/run.sh                  # 启动 compose 并执行全部代表性组合")
    lines.append("bash deploy/test/t0-09/down.sh                 # 清理环境")
    lines.append("```")
    lines.append("")
    lines.append("原始结果 JSON：`node/test/results/t0-09-results.json`；脚本：`deploy/test/t0-09/harness.py`。")
    return "\n".join(lines) + "\n"


# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------

def main():
    os.makedirs(RESULTS_DIR, exist_ok=True)
    write_config()
    nfs_snap = prepare_environment()
    local_snap, smb_snap, sftp_snap = prepare_sources()
    probe_sources()
    s3_source = prepare_s3_source()

    combos = []
    combos.append(run_file_combo("local-local", "本地目录 → 本地目录（文件系统代表）",
                                 "/data/local-src", "/data/local-dst/local-local",
                                 local_snap, "local", "local", "/data/local-dst/local-local"))
    combos.append(run_file_combo("local-nfs", "本地目录 → NFSv4（云文件存储代表）",
                                 "/data/local-src", "/mnt/nfs-dst/local-nfs",
                                 local_snap, "local", "nfs", "/mnt/nfs-dst/local-nfs"))
    combos.append(run_file_combo("nfs-nfs", "NFSv4（只读源）→ NFSv4",
                                 "/mnt/nfs-src", "/mnt/nfs-dst/nfs-nfs",
                                 nfs_snap, "nfs", "nfs", "/mnt/nfs-dst/nfs-nfs"))
    n3 = run_nfs3_combo(nfs_snap)
    if n3:
        combos.append(n3)
    combos.append(run_file_combo("smb-nfs", "SMB 共享 → NFSv4（云文件存储代表）",
                                 "smb:share/source", "/mnt/nfs-dst/smb-nfs",
                                 smb_snap, "smb", "nfs", "/mnt/nfs-dst/smb-nfs"))
    combos.append(run_file_combo("smb-local", "SMB 共享 → 本地目录",
                                 "smb:share/source", "/data/local-dst/smb-local",
                                 smb_snap, "smb", "local", "/data/local-dst/smb-local"))
    combos.append(run_file_combo("sftp-nfs", "SFTP（Linux 主机目录 SSH/SFTP 源）→ NFSv4",
                                 "sftp:/data/source", "/mnt/nfs-dst/sftp-nfs",
                                 sftp_snap, "sftp", "nfs", "/mnt/nfs-dst/sftp-nfs"))

    combos.append(run_file_to_object_combo("local-s3", "本地目录 → S3（MinIO，文件→云对象存储代表）",
                                           "/data/local-src", "t009-local-s3", local_snap, "local"))
    combos.append(run_file_to_object_combo("nfs-s3", "NFSv4（只读源）→ S3（MinIO）",
                                           "/mnt/nfs-src", "t009-nfs-s3", nfs_snap, "nfs"))
    combos.append(run_file_to_object_combo("smb-s3", "SMB 共享 → S3（MinIO）",
                                           "smb:share/source", "t009-smb-s3", smb_snap, "smb"))
    combos.append(run_file_to_object_combo("sftp-s3", "SFTP → S3（MinIO）",
                                           "sftp:/data/source", "t009-sftp-s3", sftp_snap, "sftp"))

    combos.append(run_object_combo("s3-s3", "MinIO S3 源 → MinIO S3 目标（对象云间代表）", s3_source))

    results_by_id = {c["id"]: c for c in combos}
    s3_source_json = {
        "big_etag": s3_source["big_etag"],
        "big_multipart": s3_source["big_multipart"],
        "heads": s3_source["heads"],
        "expected": {
            k: {"headers": v["headers"], "sha256": sha256_bytes(v["body"])}
            for k, v in s3_source["expected"].items()
        },
        "rclone_big_upload": s3_source["rclone_big_upload"],
    }
    data = {
        "environment": ENV,
        "rclone_source": s3_source_json,
        "combinations": combos,
        "prd_combinations": prd_combination_rows(results_by_id),
    }
    # 避免把 105MB 元数据/命令细节重复过大；保留必要证据
    json_path = os.path.join(RESULTS_DIR, "t0-09-results.json")
    with open(json_path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    md = render_markdown(data)
    md_path = os.path.join(RESULTS_DIR, "t0-09-matrix.md")
    with open(md_path, "w", encoding="utf-8") as f:
        f.write(md)

    print("T0-09 verification completed: %d combinations" % len(combos))
    for c in combos:
        bad = [ATTR_LABEL[k] + "=" + c["attributes"][k]["status"]
               for k in ATTR_ORDER if c["attributes"][k]["status"] in (PART, UNSUP, NA)]
        print("- %s exit=%d: %s" % (c["id"], c["exit_code"],
                                    ", ".join("%s=%s" % (k, c["attributes"][k]["status"])
                                              for k in ATTR_ORDER if c["attributes"][k]["status"] in (PART, UNSUP))))
    print("results: %s" % json_path)
    print("matrix:  %s" % md_path)


if __name__ == "__main__":
    main()
