package rclone

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"
)

func TestLocationKindIsFileStorage(t *testing.T) {
	for _, k := range []LocationKind{LocationLocalFS, LocationNFS, LocationSMB, LocationSFTP} {
		if !k.IsFileStorage() {
			t.Errorf("%s should be file storage", k)
		}
	}
	if LocationObjectS3.IsFileStorage() {
		t.Fatal("object-s3 is not file storage")
	}
	if LocationKind("").IsFileStorage() {
		t.Fatal("empty kind is not file storage")
	}
}

func TestDiffFileAttr(t *testing.T) {
	now := time.Date(2020, 1, 2, 3, 4, 5, 0, time.UTC)
	base := FileAttr{Path: "/a", Mode: 0o640, UID: 1001, GID: 1002, ModTime: now}
	if d := DiffFileAttr(base, base); len(d) != 0 {
		t.Fatalf("same attrs diff = %v", d)
	}
	// 1s 容差内视为一致
	closeTime := base
	closeTime.ModTime = now.Add(900 * time.Millisecond)
	if d := DiffFileAttr(base, closeTime); len(d) != 0 {
		t.Fatalf("within tolerance diff = %v", d)
	}
	diff := base
	diff.Mode = 0o644
	diff.UID = 0
	diff.GID = 0
	diff.ModTime = now.Add(2 * time.Second)
	got := DiffFileAttr(base, diff)
	want := []string{"uid", "gid", "mode", "mtime"}
	if len(got) != len(want) {
		t.Fatalf("diff = %v, want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("diff = %v, want %v", got, want)
		}
	}
	// 目录/文件类型不一致
	if d := DiffFileAttr(base, FileAttr{IsDir: true}); len(d) != 1 || d[0] != "type" {
		t.Fatalf("type diff = %v", d)
	}
	// 0 时间比较
	zero := base
	zero.ModTime = time.Time{}
	if d := DiffFileAttr(base, zero); len(d) != 1 || d[0] != "mtime" {
		t.Fatalf("zero time diff = %v", d)
	}
	if d := DiffFileAttr(zero, zero); len(d) != 0 {
		t.Fatalf("both zero diff = %v", d)
	}
	// 符号链接
	link := FileAttr{Path: "/l", IsSymlink: true, LinkTarget: "a.txt"}
	if d := DiffFileAttr(link, link); len(d) != 0 {
		t.Fatalf("same link diff = %v", d)
	}
	if d := DiffFileAttr(link, FileAttr{Path: "/l", IsSymlink: true, LinkTarget: "b.txt"}); len(d) != 1 || d[0] != "link_target" {
		t.Fatalf("link target diff = %v", d)
	}
	if d := DiffFileAttr(link, FileAttr{Path: "/l"}); len(d) != 1 || d[0] != "type" {
		t.Fatalf("link type diff = %v", d)
	}
}

func TestBuildFileFixCommands(t *testing.T) {
	mt := time.Date(2020, 1, 2, 3, 4, 5, 123000000, time.UTC)
	desired := FileAttr{Path: "/target/a", Mode: 0o640, UID: 1001, GID: 1002, ModTime: mt}
	actual := FileAttr{Path: "/target/a", Mode: 0o644, UID: 0, GID: 0, ModTime: mt.Add(-10 * time.Second)}
	cmds, err := BuildFileFixCommands("/target/a", desired, actual)
	if err != nil {
		t.Fatal(err)
	}
	if len(cmds) != 3 {
		t.Fatalf("cmds = %+v", cmds)
	}
	if cmds[0].Name != "chown" || strings.Join(cmds[0].Args, " ") != "1001:1002 -- /target/a" {
		t.Fatalf("chown = %+v", cmds[0])
	}
	if cmds[1].Name != "chmod" || strings.Join(cmds[1].Args, " ") != "0640 -- /target/a" {
		t.Fatalf("chmod = %+v", cmds[1])
	}
	if cmds[2].Name != "touch" || cmds[2].Args[0] != "-c" || cmds[2].Args[1] != "-d" || cmds[2].Args[2] != "2020-01-02T03:04:05.123Z" {
		t.Fatalf("touch = %+v", cmds[2])
	}
	if !strings.Contains(cmds[0].String(), "chown 1001:1002") || cmds[0].Reason == "" {
		t.Fatalf("String/Reason = %q %q", cmds[0].String(), cmds[0].Reason)
	}
	// 无差异
	cmds, err = BuildFileFixCommands("/target/a", desired, desired)
	if err != nil || len(cmds) != 0 {
		t.Fatalf("no-diff cmds = %+v, %v", cmds, err)
	}
	// 0 mtime 不生成 touch
	d2 := desired
	d2.ModTime = time.Time{}
	cmds, err = BuildFileFixCommands("/x", d2, actual)
	if err != nil {
		t.Fatal(err)
	}
	for _, c := range cmds {
		if c.Name == "touch" {
			t.Fatalf("zero desired mtime should not touch: %+v", cmds)
		}
	}
	// 符号链接重建
	desLink := FileAttr{Path: "/l", IsSymlink: true, LinkTarget: "a.txt"}
	cmds, err = BuildFileFixCommands("/l", desLink, FileAttr{Path: "/l"})
	if err != nil || len(cmds) != 2 || cmds[0].Name != "rm" || cmds[1].Name != "ln" {
		t.Fatalf("symlink fix = %+v, %v", cmds, err)
	}
	if strings.Join(cmds[1].Args, " ") != "-s -- a.txt /l" {
		t.Fatalf("ln args = %v", cmds[1].Args)
	}
	cmds, err = BuildFileFixCommands("/l", desLink, desLink)
	if err != nil || len(cmds) != 0 {
		t.Fatalf("same link = %+v, %v", cmds, err)
	}
	cmds, err = BuildFileFixCommands("/l", desLink, FileAttr{Path: "/l", IsSymlink: true, LinkTarget: "old"})
	if err != nil || len(cmds) != 2 {
		t.Fatalf("changed link = %+v, %v", cmds, err)
	}
	// 错误场景
	if _, err := BuildFileFixCommands("", desired, actual); err == nil {
		t.Fatal("empty targetPath should error")
	}
	if _, err := BuildFileFixCommands("/x", FileAttr{IsDir: false}, FileAttr{IsSymlink: true}); err == nil {
		t.Fatal("target symlink with non-symlink desired should error")
	}
	if _, err := BuildFileFixCommands("/x", FileAttr{IsDir: true}, FileAttr{IsDir: false}); err == nil {
		t.Fatal("type mismatch should error")
	}
}

func TestBuildObjectMetadataFixRequest(t *testing.T) {
	meta := ObjectMetadata{
		Bucket:             "bucket-1",
		Key:                "dir/中文 文件.txt",
		ContentType:        "text/plain; charset=utf-8",
		ContentEncoding:    "gzip",
		CacheControl:       "max-age=3600",
		ContentDisposition: `attachment; filename="report.txt"`,
		UserMetadata: map[string]string{
			"Author":           "alice",
			"x-amz-meta-Token": "v2",
			"project":          "t0-09",
		},
		StorageClass: StorageClassStandardIA,
	}
	req, err := BuildObjectMetadataFixRequest("https://s3.example.com/", meta)
	if err != nil {
		t.Fatal(err)
	}
	if req.Method != "PUT" {
		t.Fatalf("method = %s", req.Method)
	}
	if req.URL != "https://s3.example.com/bucket-1/dir/%E4%B8%AD%E6%96%87%20%E6%96%87%E4%BB%B6.txt" {
		t.Fatalf("url = %s", req.URL)
	}
	wantHeaders := map[string]string{
		"x-amz-copy-source":        "/bucket-1/dir/%E4%B8%AD%E6%96%87%20%E6%96%87%E4%BB%B6.txt",
		"x-amz-metadata-directive": "REPLACE",
		"Content-Type":             "text/plain; charset=utf-8",
		"Content-Encoding":         "gzip",
		"Cache-Control":            "max-age=3600",
		"Content-Disposition":      `attachment; filename="report.txt"`,
		"x-amz-storage-class":      "STANDARD_IA",
		"x-amz-meta-author":        "alice",
		"x-amz-meta-token":         "v2",
		"x-amz-meta-project":       "t0-09",
	}
	for k, want := range wantHeaders {
		if got := req.Headers[k]; got != want {
			t.Errorf("header %s = %q, want %q", k, got, want)
		}
	}
	if len(req.Headers) != len(wantHeaders) {
		t.Errorf("headers count = %d: %v", len(req.Headers), req.Headers)
	}
	// 最小合法元数据
	minReq, err := BuildObjectMetadataFixRequest("http://minio:9000", ObjectMetadata{Bucket: "b", Key: "k.txt"})
	if err != nil {
		t.Fatal(err)
	}
	if minReq.URL != "http://minio:9000/b/k.txt" || minReq.Headers["x-amz-copy-source"] != "/b/k.txt" {
		t.Fatalf("min req = %+v", minReq)
	}
	// 错误场景
	badMetas := []struct {
		base string
		meta ObjectMetadata
	}{
		{"", ObjectMetadata{Bucket: "b", Key: "k"}},
		{"ftp://x", ObjectMetadata{Bucket: "b", Key: "k"}},
		{"http://x", ObjectMetadata{Bucket: "", Key: "k"}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: ""}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", StorageClass: "BAD"}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", ContentType: "a\r\nbad"}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", UserMetadata: map[string]string{"": "v"}}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", UserMetadata: map[string]string{"x-amz-meta-": "v"}}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", UserMetadata: map[string]string{"bad key": "v"}}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", UserMetadata: map[string]string{"k": "v\n"}}},
		{"http://x", ObjectMetadata{Bucket: "b", Key: "k", CacheControl: "v\x00"}},
	}
	for i, tc := range badMetas {
		if _, err := BuildObjectMetadataFixRequest(tc.base, tc.meta); err == nil {
			t.Errorf("bad[%d] expected error: %+v", i, tc)
		}
	}
}

type fakeS3Doer struct {
	base string
	req  S3Request
	err  error
}

func (f *fakeS3Doer) DoS3Request(ctx context.Context, baseURL string, req S3Request) error {
	f.base, f.req = baseURL, req
	return f.err
}

func TestAttributeSyncer(t *testing.T) {
	// FixFile 只生成命令（Cmd 为 nil）
	var nilSyncer *AttributeSyncer
	mt := time.Date(2020, 1, 2, 3, 4, 5, 0, time.UTC)
	desired := FileAttr{Path: "/x", Mode: 0o600, UID: 1, GID: 2, ModTime: mt}
	actual := FileAttr{Path: "/x", Mode: 0o644, UID: 0, GID: 0}
	cmds, err := nilSyncer.FixFile(context.Background(), "/x", desired, actual)
	if err != nil || len(cmds) != 3 {
		t.Fatalf("FixFile(nil) = %+v, %v", cmds, err)
	}
	// FixFile 通过注入 runner 执行
	fc := &fakeCmd{}
	syncer := &AttributeSyncer{Cmd: fc}
	cmds, err = syncer.FixFile(context.Background(), "/x", desired, actual)
	if err != nil || len(fc.calls) != len(cmds) {
		t.Fatalf("FixFile calls = %d, err=%v", len(fc.calls), err)
	}
	if fc.calls[0][0] != "chown" || fc.calls[1][0] != "chmod" || fc.calls[2][0] != "touch" {
		t.Fatalf("calls = %+v", fc.calls)
	}
	// 命令失败
	fcErr := &fakeCmd{err: &ExitError{Code: 1, Stderr: "chown failed"}}
	_, err = (&AttributeSyncer{Cmd: fcErr}).FixFile(context.Background(), "/x", desired, actual)
	if err == nil || !strings.Contains(err.Error(), "chown") {
		t.Fatalf("expected chown error, got %v", err)
	}
	// 生成错误传递
	if _, err := (&AttributeSyncer{}).FixFile(context.Background(), "", desired, actual); err == nil {
		t.Fatal("expected error")
	}
	// 无差异不执行命令
	fcSame := &fakeCmd{}
	if _, err := (&AttributeSyncer{Cmd: fcSame}).FixFile(context.Background(), "/x", desired, desired); err != nil || len(fcSame.calls) != 0 {
		t.Fatalf("no-diff FixFile err=%v calls=%d", err, len(fcSame.calls))
	}

	meta := ObjectMetadata{Bucket: "b", Key: "k", ContentType: "text/plain"}
	req, err := (&AttributeSyncer{}).FixObjectMetadata(context.Background(), "http://x", meta)
	if err != nil || req.Headers["Content-Type"] != "text/plain" {
		t.Fatalf("FixObjectMetadata(nil) = %+v, %v", req, err)
	}
	doer := &fakeS3Doer{}
	syncer2 := &AttributeSyncer{Requests: doer}
	req, err = syncer2.FixObjectMetadata(context.Background(), "http://x", meta)
	if err != nil || doer.base != "http://x" || doer.req.URL != req.URL {
		t.Fatalf("FixObjectMetadata doer = %+v, err=%v", doer, err)
	}
	doerErr := &fakeS3Doer{err: errors.New("s3 down")}
	_, err = (&AttributeSyncer{Requests: doerErr}).FixObjectMetadata(context.Background(), "http://x", meta)
	if err == nil || !strings.Contains(err.Error(), "s3 down") {
		t.Fatalf("expected request error, got %v", err)
	}
	if _, err := (&AttributeSyncer{}).FixObjectMetadata(context.Background(), "", meta); err == nil {
		t.Fatal("expected validation error")
	}
}
