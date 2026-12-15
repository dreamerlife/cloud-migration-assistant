package rclone

import (
	"context"
	"errors"
	"os/exec"
	"reflect"
	"strings"
	"testing"
)

type fakeCmd struct {
	calls   [][]string
	stdout  []byte
	stderr  []byte
	err     error
	perCall func(name string, args []string) ([]byte, []byte, error)
}

func (f *fakeCmd) Run(ctx context.Context, name string, args ...string) ([]byte, []byte, error) {
	f.calls = append(f.calls, append([]string{name}, args...))
	if f.perCall != nil {
		return f.perCall(name, args)
	}
	return f.stdout, f.stderr, f.err
}

func TestRunnerCopySuccess(t *testing.T) {
	f := &fakeCmd{stdout: []byte("out"), stderr: []byte("err")}
	r := &Runner{Binary: "/usr/bin/rclone", Cmd: f}
	res, err := r.Copy(context.Background(), OpCopy, "a", "b", DefaultOptions())
	if err != nil {
		t.Fatalf("Copy error: %v", err)
	}
	if len(f.calls) != 1 || f.calls[0][0] != "/usr/bin/rclone" || f.calls[0][1] != "copy" {
		t.Fatalf("unexpected call: %#v", f.calls)
	}
	if res.ExitCode != 0 || string(res.Stdout) != "out" || string(res.Stderr) != "err" {
		t.Fatalf("unexpected result: %+v", res)
	}
	if !strings.Contains(res.CommandLine(), "/usr/bin/rclone copy a b") {
		t.Fatalf("CommandLine = %q", res.CommandLine())
	}
}

func TestRunnerDefaultsAndErrors(t *testing.T) {
	// 默认 binary / cwd；使用真实 shell 命令验证 ExecCommandRunner
	r := &Runner{}
	res, err := r.RunArgs(context.Background(), "version")
	if err != nil {
		// 若环境无 rclone，则注入 fake 测试错误路径
		f := &fakeCmd{err: &ExitError{Code: 3, Stderr: "boom"}}
		r2 := &Runner{Cmd: f}
		res, err = r2.Copy(context.Background(), "", "a", "b", DefaultOptions())
		if err == nil {
			t.Fatal("expected error")
		}
	}
	_ = res

	f := &fakeCmd{err: &ExitError{Code: 2, Stderr: "bad things"}}
	r2 := &Runner{Cmd: f}
	res2, err := r2.Copy(context.Background(), OpCopy, "a", "b", DefaultOptions())
	if err == nil {
		t.Fatal("expected ExitError")
	}
	if res2.ExitCode != 2 {
		t.Fatalf("ExitCode = %d, want 2", res2.ExitCode)
	}
	if !strings.Contains(err.Error(), "退出码 2") || !strings.Contains(err.Error(), "bad things") {
		t.Fatalf("unexpected error: %v", err)
	}

	f3 := &fakeCmd{err: errors.New("exec failed")}
	res3, err := (&Runner{Binary: "rclone", Cmd: f3}).RunArgs(context.Background(), "lsd", "a:")
	if err == nil || res3.ExitCode != -1 {
		t.Fatalf("res=%+v err=%v", res3, err)
	}

	// 参数错误不执行进程
	f4 := &fakeCmd{}
	_, err = (&Runner{Cmd: f4}).Copy(context.Background(), OpCopy, "", "b", DefaultOptions())
	if err == nil || len(f4.calls) != 0 {
		t.Fatalf("参数错误应直接返回且不调用进程: err=%v calls=%d", err, len(f4.calls))
	}
}

func TestRunnerRunWithProgress(t *testing.T) {
	logLine := `{"level":"error","msg":"failed file","object":"a.txt"}` + "\n" +
		`{"level":"info","msg":"stats","stats":{"bytes":50,"totalBytes":100,"transfers":1,"totalTransfers":2,"errors":0,"elapsedTime":1.5,"speed":10.0,"eta":2.5}}` + "\n"
	f := &fakeCmd{stderr: []byte(logLine)}
	r := &Runner{Cmd: f}
	res, tracker, err := r.RunWithProgress(context.Background(), OpCopy, "a", "b", DefaultOptions())
	if err != nil {
		t.Fatal(err)
	}
	if tracker.Latest.Bytes != 50 || tracker.Latest.Percent() != 50 {
		t.Fatalf("unexpected stats: %+v", tracker.Latest)
	}
	if len(tracker.Events) != 1 || tracker.Events[0].Object != "a.txt" {
		t.Fatalf("unexpected events: %+v", tracker.Events)
	}
	if !strings.Contains(string(res.Stdout), "bytes=50/100") {
		t.Fatalf("stdout summary = %q", res.Stdout)
	}
	// 无效参数
	_, _, err = r.RunWithProgress(context.Background(), OpCopy, "", "b", DefaultOptions())
	if err == nil {
		t.Fatal("expected error")
	}
}

func TestExecCommandRunner(t *testing.T) {
	if _, err := exec.LookPath("sh"); err != nil {
		t.Skip("no sh")
	}
	er := ExecCommandRunner{}
	out, stderr, err := er.Run(context.Background(), "sh", "-c", "echo out; echo err >&2")
	if err != nil {
		t.Fatal(err)
	}
	if strings.TrimSpace(string(out)) != "out" || strings.TrimSpace(string(stderr)) != "err" {
		t.Fatalf("out=%q stderr=%q", out, stderr)
	}
	out, stderr, err = er.Run(context.Background(), "sh", "-c", "echo bad >&2; exit 7")
	if err == nil {
		t.Fatal("expected error")
	}
	var exitErr *ExitError
	if !errors.As(err, &exitErr) || exitErr.Code != 7 {
		t.Fatalf("err = %v", err)
	}
	if !strings.Contains(string(stderr), "bad") || len(out) != 0 {
		t.Fatalf("out=%q stderr=%q", out, stderr)
	}
	if _, _, err := er.Run(context.Background(), "/nonexistent/command-xyz"); err == nil {
		t.Fatal("expected start error")
	}
}

func TestExitErrorFormatting(t *testing.T) {
	e := &ExitError{Code: 1, Stderr: "stderr", Err: errors.New("cause")}
	if !strings.Contains(e.Error(), "cause") || e.Unwrap() == nil {
		t.Fatalf("bad Error(): %s", e.Error())
	}
	e2 := &ExitError{Code: 2, Stderr: "  x  "}
	if strings.Contains(e2.Error(), "cause") || !strings.Contains(e2.Error(), "x") {
		t.Fatalf("bad Error(): %s", e2.Error())
	}
}

func TestRunnerBuildArgsOverridesOp(t *testing.T) {
	o := DefaultOptions()
	args, err := (&Runner{}).BuildArgs(OpSync, "a", "b", o)
	if err != nil {
		t.Fatal(err)
	}
	wantPrefix := []string{"sync", "a", "b"}
	if !reflect.DeepEqual(args[:3], wantPrefix) {
		t.Fatalf("args prefix = %v", args[:3])
	}
}
