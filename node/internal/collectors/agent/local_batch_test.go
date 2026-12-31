package agent

import (
	"strings"
	"testing"
)

func TestPowerShellBatchScriptFramesAndRoundTrip(t *testing.T) {
	commands := []string{"Get-Date", "Get-Service w32time"}
	script := buildPowerShellBatchScript(commands)
	if !strings.Contains(script, batchBeginMarker(0)) || !strings.Contains(script, batchEndMarker(1)) {
		t.Fatalf("markers missing: %s", script)
	}
	// 模拟 PowerShell 输出：命令 0 成功输出 JSON，命令 1 失败（try/catch 写入错误文本）。
	stdout := strings.Join([]string{
		"noise before first frame ignored",
		batchBeginMarker(0), "0", `{"ok":true}`, "",
		batchEndMarker(0),
		batchBeginMarker(1), "1", "Access denied", "",
		batchEndMarker(1),
	}, "\n")
	results, frames := parsePowerShellBatchOutput([]byte(stdout), 2)
	if frames != 2 {
		t.Fatalf("frames = %d, want 2", frames)
	}
	if results[0].ExitCode != 0 || string(results[0].Stdout) != `{"ok":true}` {
		t.Fatalf("frame 0 = %+v", results[0])
	}
	if results[1].ExitCode != 1 || !strings.Contains(string(results[1].Stdout), "Access denied") {
		t.Fatalf("frame 1 = %+v", results[1])
	}
}

func TestPowerShellBatchMissingFrameIsFailure(t *testing.T) {
	stdout := strings.Join([]string{batchBeginMarker(0), "0", "ok", "", batchEndMarker(0),
		batchBeginMarker(1), "0", "unfinished"}, "\n")
	results, frames := parsePowerShellBatchOutput([]byte(stdout), 2)
	if frames != 1 {
		t.Fatalf("frames = %d, want 1", frames)
	}
	if results[0].ExitCode != 0 {
		t.Fatalf("frame 0 = %+v", results[0])
	}
	if results[1].ExitCode != 1 || !strings.Contains(string(results[1].Stderr), "missing") {
		t.Fatalf("missing frame must not be treated as success: %+v", results[1])
	}
}

func TestChunkBatchCommandsKeepsScriptLengthBounded(t *testing.T) {
	commands := make([]string, 0, 20)
	for i := 0; i < 20; i++ {
		commands = append(commands, strings.Repeat("x", 200))
	}
	chunks := chunkBatchCommands(commands, 1200)
	if len(chunks) < 2 {
		t.Fatalf("expected multiple chunks, got %d", len(chunks))
	}
	total := 0
	for _, chunk := range chunks {
		total += len(chunk)
		script := buildPowerShellBatchScript(chunk)
		if len(chunk) > 1 && len(script) > 1200 {
			t.Fatalf("chunk script length %d exceeds bound", len(script))
		}
	}
	if total != len(commands) {
		t.Fatalf("commands lost while chunking: %d != %d", total, len(commands))
	}
}
