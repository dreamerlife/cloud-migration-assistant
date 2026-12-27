package agent

import (
	"fmt"
	"strconv"
	"strings"

	"cma/node/internal/executor"
)

const (
	batchMarkerPrefix = "##CMA-BATCH-"
	// maxBatchScriptChars 单次 PowerShell 批处理脚本的最大字符数（UTF-16 编码后仍远低于
	// CreateProcess 32767 字符的命令行上限）。
	maxBatchScriptChars = 6000
)

func batchBeginMarker(i int) string { return fmt.Sprintf("%s%d-BEGIN##", batchMarkerPrefix, i) }

func batchEndMarker(i int) string { return fmt.Sprintf("%s%d-END##", batchMarkerPrefix, i) }

// buildPowerShellBatchScript 生成一次 PowerShell 调用内依次执行多条白名单命令并带边界标记输出的脚本。
// 每条命令的输出（含错误流合并）与退出码独立成帧，等价于逐条启动 PowerShell 执行。
func buildPowerShellBatchScript(commands []string) string {
	var b strings.Builder
	b.WriteString("[Console]::OutputEncoding=New-Object System.Text.UTF8Encoding($false);$ErrorActionPreference='Continue';")
	for i, command := range commands {
		fmt.Fprintf(&b,
			"try{$__r=& { %s } 2>&1 | Out-String;$__c=0}catch{$__r=$_.Exception.Message;$__c=1};"+
				"[Console]::Out.WriteLine('%s');[Console]::Out.WriteLine($__c);[Console]::Out.Write($__r);"+
				"[Console]::Out.WriteLine('');[Console]::Out.WriteLine('%s');",
			command, batchBeginMarker(i), batchEndMarker(i))
	}
	return b.String()
}

// chunkBatchCommands 按生成脚本长度把命令分组，确保每条 PowerShell 调用的命令行长度受控。
func chunkBatchCommands(commands []string, maxChars int) [][]string {
	if maxChars <= 0 {
		maxChars = maxBatchScriptChars
	}
	var chunks [][]string
	var current []string
	for _, command := range commands {
		candidate := append(append([]string(nil), current...), command)
		if len(current) > 0 && len(buildPowerShellBatchScript(candidate)) > maxChars {
			chunks = append(chunks, current)
			current = []string{command}
			continue
		}
		current = candidate
	}
	if len(current) > 0 {
		chunks = append(chunks, current)
	}
	return chunks
}

// parsePowerShellBatchOutput 解析批量脚本输出：第 i 条结果对应第 i 个 BEGIN/END 帧，
// 帧内首行为退出码，其余为合并输出。缺失或截断的帧标记为失败（不静默视为成功）。
func parsePowerShellBatchOutput(stdout []byte, count int) ([]executor.CommandResult, int) {
	results := make([]executor.CommandResult, count)
	for i := range results {
		results[i].ExitCode = -1
	}
	text := strings.ReplaceAll(string(stdout), "\r\n", "\n")
	lines := strings.Split(text, "\n")
	pending := -1
	frames := 0
	awaitingCode := false
	var out strings.Builder
	for _, line := range lines {
		if awaitingCode {
			code, err := strconv.Atoi(strings.TrimSpace(line))
			if err == nil && pending >= 0 && pending < count {
				results[pending].ExitCode = code
			} else {
				results[pending].Stderr = []byte("invalid batch exit code")
				results[pending].ExitCode = 1
			}
			awaitingCode = false
			out.Reset()
			continue
		}
		if pending >= 0 {
			if line == batchEndMarker(pending) {
				results[pending].Stdout = []byte(strings.TrimRight(out.String(), "\n"))
				frames++
				pending = -1
				continue
			}
			if out.Len() > 0 {
				out.WriteByte('\n')
			}
			out.WriteString(line)
			continue
		}
		if strings.HasPrefix(line, batchMarkerPrefix) && strings.HasSuffix(line, "-BEGIN##") {
			idxText := strings.TrimSuffix(strings.TrimPrefix(line, batchMarkerPrefix), "-BEGIN##")
			if idx, err := strconv.Atoi(idxText); err == nil && idx >= 0 && idx < count {
				pending = idx
				awaitingCode = true
				out.Reset()
			}
		}
	}
	for i := range results {
		if results[i].ExitCode < 0 {
			results[i].ExitCode = 1
			results[i].Stderr = []byte("batch command output missing or truncated")
		}
	}
	return results, frames
}
