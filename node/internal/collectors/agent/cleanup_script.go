package agent

import "strconv"

// buildWindowsCleanupScript 生成进程退出后清理程序文件、归属标记与空目录的 PowerShell 脚本。
// 仅删除给定 Agent 文件名；目录中仍有其他文件时保留 .cma-agent 标记与目录（保护客户文件并允许重装）。
func buildWindowsCleanupScript(parentPID int, dir string, names []string) string {
	quotedDir := "'" + psQuote(dir) + "'"
	var namesExpr string
	for i, name := range names {
		if i > 0 {
			namesExpr += ","
		}
		namesExpr += "'" + psQuote(name) + "'"
	}
	return "$ErrorActionPreference='SilentlyContinue';" +
		"$p=" + strconv.Itoa(parentPID) + ";" +
		"for($i=0;$i -lt 240;$i++){if(-not (Get-Process -Id $p -ErrorAction SilentlyContinue)){break};Start-Sleep -Milliseconds 500};" +
		"$d=" + quotedDir + ";" +
		"foreach($n in @(" + namesExpr + ")){Remove-Item -LiteralPath (Join-Path $d $n) -Force -ErrorAction SilentlyContinue};" +
		"if(-not (Get-ChildItem -LiteralPath $d -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -ne '.cma-agent' })){" +
		"Remove-Item -LiteralPath (Join-Path $d '.cma-agent') -Force -ErrorAction SilentlyContinue;" +
		"Remove-Item -LiteralPath $d -Force -ErrorAction SilentlyContinue}"
}

// psQuote 按 PowerShell 单引号字面量规则转义（单引号双写）。
func psQuote(value string) string {
	out := make([]rune, 0, len(value))
	for _, r := range value {
		if r == '\'' {
			out = append(out, '\'', '\'')
			continue
		}
		out = append(out, r)
	}
	return string(out)
}
