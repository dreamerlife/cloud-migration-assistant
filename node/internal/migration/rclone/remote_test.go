package rclone

import (
	"bytes"
	"os"
	"strings"
	"testing"
)

func TestS3ProviderForCloud(t *testing.T) {
	cases := map[string]S3Provider{
		"minio": S3MinIO, "MinIO": S3MinIO,
		"oss": S3AliyunOSS, "aliyun": S3AliyunOSS, "alibaba": S3AliyunOSS,
		"obs": S3HuaweiOBS, "huawei": S3HuaweiOBS,
		"cos": S3TencentCOS, "tencent": S3TencentCOS,
		"zos": S3ChinaTelecomZOS, "ctyun": S3ChinaTelecomZOS, "chinatelecom": S3ChinaTelecomZOS,
		"aws": S3AWS, "s3": S3Other, "other": S3Other,
	}
	for in, want := range cases {
		got, err := S3ProviderForCloud(in)
		if err != nil || got != want {
			t.Errorf("S3ProviderForCloud(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	if _, err := S3ProviderForCloud("unknown-cloud"); err == nil {
		t.Fatal("expected error for unknown cloud")
	}
}

func TestObscureReveal(t *testing.T) {
	// 由 rclone v1.76.1 `rclone obscure hello` 生成
	known := "kUZskNooYWgozodc2jQCJqhhcTkD"
	plain, err := Reveal(known)
	if err != nil || plain != "hello" {
		t.Fatalf("Reveal(%q) = %q, %v; want hello", known, plain, err)
	}
	ob, err := Obscure("cma-secret-password")
	if err != nil {
		t.Fatal(err)
	}
	if ob == "cma-secret-password" || strings.Contains(ob, "secret") {
		t.Fatal("obscured value should not contain plaintext")
	}
	back, err := Reveal(ob)
	if err != nil || back != "cma-secret-password" {
		t.Fatalf("roundtrip = %q, %v", back, err)
	}
	ob2, err := Obscure("cma-secret-password")
	if err != nil {
		t.Fatal(err)
	}
	if ob2 == ob {
		t.Fatal("Obscure 应使用随机 IV，两次结果不应相同")
	}
	if _, err := Reveal("not-base64!!!"); err == nil {
		t.Fatal("expected error for invalid base64")
	}
	if _, err := Reveal("c2hvcnQ"); err == nil {
		t.Fatal("expected error for too short value")
	}
}

func TestNFSMount(t *testing.T) {
	m := NFSMount{Server: "nfs-src", Export: "/", MountPoint: "/mnt/nfs", Version: "4", ReadOnly: true}
	args, err := m.MountArgs()
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"-t", "nfs", "-o", "vers=4,ro", "nfs-src:/", "/mnt/nfs"}
	if strings.Join(args, " ") != strings.Join(want, " ") {
		t.Fatalf("mount args = %v, want %v", args, want)
	}
	m3 := NFSMount{Server: "s", Export: "/export", MountPoint: "/m", Version: "3", Options: []string{"nolock"}}
	args, err = m3.MountArgs()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(strings.Join(args, " "), "vers=3,rw,nolock") {
		t.Fatalf("unexpected v3 args: %v", args)
	}
	bad := []NFSMount{
		{Export: "/", MountPoint: "/m", Version: "4"},
		{Server: "s", Export: "/", Version: "4"},
		{Server: "s", Export: "/", MountPoint: "rel", Version: "4"},
		{Server: "s", Export: "/", MountPoint: "/m", Version: "5"},
		{Server: "s", MountPoint: "/m", Version: "4"},
	}
	for i, b := range bad {
		if err := b.Validate(); err == nil {
			t.Errorf("bad[%d] expected error", i)
		}
	}
}

func TestRemoteSectionS3(t *testing.T) {
	r := &RemoteConfig{
		Name: "dst", Type: RemoteS3, Provider: S3MinIO,
		Endpoint: "http://minio:9000", Region: "us-east-1",
		AccessKeyID: "ak", SecretAccessKey: "sk",
		StorageClass: StorageClassStandardIA, ForcePathStyle: true, NoCheckBucket: true,
	}
	sec, err := r.Section()
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{
		"[dst]", "type = s3", "provider = Minio", "endpoint = http://minio:9000",
		"region = us-east-1", "access_key_id = ak", "secret_access_key = sk",
		"storage_class = STANDARD_IA", "force_path_style = true", "no_check_bucket = true",
	} {
		if !strings.Contains(sec, want) {
			t.Errorf("section missing %q:\n%s", want, sec)
		}
	}
	if r.Path("bucket/prefix") != "dst:bucket/prefix" {
		t.Fatal("unexpected Path")
	}
}

func TestRemoteSectionOtherTypes(t *testing.T) {
	local := &RemoteConfig{Name: "l", Type: RemoteLocal}
	sec, err := local.Section()
	if err != nil || !strings.Contains(sec, "type = local") {
		t.Fatalf("local section = %q, %v", sec, err)
	}

	nfs := &RemoteConfig{Name: "nfsdst", Type: RemoteNFS, NFS: &NFSMount{
		Server: "nfs", Export: "/", MountPoint: "/mnt/nfs", Version: "4"}}
	sec, err = nfs.Section()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(sec, "type = local") || strings.Contains(sec, "type = nfs") {
		t.Fatalf("NFS 应渲染为 local: %q", sec)
	}

	sftp := &RemoteConfig{Name: "s", Type: RemoteSFTP, Host: "1.2.3.4", Port: 2222, User: "root", Password: "secret", KeyFile: "/key"}
	sec, err = sftp.Section()
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"type = sftp", "host = 1.2.3.4", "port = 2222", "user = root", "key_file = /key"} {
		if !strings.Contains(sec, want) {
			t.Errorf("sftp section missing %q: %s", want, sec)
		}
	}
	if strings.Contains(sec, "secret") {
		t.Fatalf("口令不应明文写入配置: %s", sec)
	}
	if !strings.Contains(sec, "pass = ") {
		t.Fatalf("sftp 应写入混淆口令: %s", sec)
	}

	smb := &RemoteConfig{Name: "smb", Type: RemoteSMB, Host: "smb", Port: 445, User: "u", Password: "p", Domain: "WORKGROUP"}
	sec, err = smb.Section()
	if err != nil {
		t.Fatal(err)
	}
	for _, want := range []string{"type = smb", "host = smb", "port = 445", "domain = WORKGROUP", "pass = "} {
		if !strings.Contains(sec, want) {
			t.Errorf("smb section missing %q: %s", want, sec)
		}
	}
	if strings.Contains(sec, "pass = p\n") {
		t.Fatalf("smb 口令不应明文: %s", sec)
	}
}

func TestRemoteValidateErrors(t *testing.T) {
	bad := []*RemoteConfig{
		nil,
		{Name: "", Type: RemoteLocal},
		{Name: "bad name", Type: RemoteLocal},
		{Name: "x", Type: "ftp"},
		{Name: "x", Type: RemoteNFS},
		{Name: "x", Type: RemoteS3, Provider: S3MinIO, AccessKeyID: "a", SecretAccessKey: "s"},
		{Name: "x", Type: RemoteS3, Provider: S3MinIO, Endpoint: "http://e"},
		{Name: "x", Type: RemoteS3, Provider: S3MinIO, Endpoint: "http://e", AccessKeyID: "a", SecretAccessKey: "s", StorageClass: "BAD"},
		{Name: "x", Type: RemoteSFTP},
		{Name: "x", Type: RemoteSFTP, Host: "h"},
		{Name: "x", Type: RemoteSFTP, Host: "h", Password: "p", Port: 70000},
		{Name: "x", Type: RemoteSMB},
		{Name: "x", Type: RemoteSMB, Host: "h", Port: -1},
	}
	for i, r := range bad {
		if err := r.Validate(); err == nil {
			t.Errorf("bad[%d] expected error: %+v", i, r)
		}
	}
	ok := &RemoteConfig{Name: "aws", Type: RemoteS3, Provider: S3AWS}
	if err := ok.Validate(); err != nil {
		t.Errorf("AWS 无需显式 AK/SK/Endpoint: %v", err)
	}
}

func TestWriteConfigAndFile(t *testing.T) {
	var buf bytes.Buffer
	r1 := &RemoteConfig{Name: "a", Type: RemoteLocal}
	r2 := &RemoteConfig{Name: "b", Type: RemoteS3, Provider: S3MinIO, Endpoint: "http://m", AccessKeyID: "k", SecretAccessKey: "s"}
	if err := WriteConfig(&buf, r1, r2); err != nil {
		t.Fatal(err)
	}
	out := buf.String()
	if !strings.HasPrefix(out, "# Generated") || !strings.Contains(out, "[a]") || !strings.Contains(out, "[b]") {
		t.Fatalf("unexpected config:\n%s", out)
	}
	if err := WriteConfig(&buf, nil); err == nil {
		t.Fatal("nil remote should error")
	}
	if err := WriteConfig(&buf, &RemoteConfig{Name: "bad", Type: RemoteS3}); err == nil {
		t.Fatal("invalid remote should error")
	}

	dir := t.TempDir()
	path, err := WriteConfigFile(dir, r1)
	if err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("config perm = %o, want 0600", info.Mode().Perm())
	}
	data, _ := os.ReadFile(path)
	if !strings.Contains(string(data), "[a]") {
		t.Fatalf("unexpected file content: %s", data)
	}
	// 错误 remote 应清理临时文件
	if _, err := WriteConfigFile(dir, &RemoteConfig{Name: "bad", Type: RemoteS3}); err == nil {
		t.Fatal("expected error")
	}
	entries, _ := os.ReadDir(dir)
	count := 0
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), "rclone-") {
			count++
		}
	}
	if count != 1 {
		t.Fatalf("临时配置文件数量 = %d，期望 1（失败的应被清理）", count)
	}
}
