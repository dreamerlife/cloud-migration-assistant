package agent

import "strings"

// splitWindowsCommandLine 按 Windows 命令行解析规则（CommandLineToArgvW 同口径）把命令行拆为参数列表：
// 空白分隔参数（引号内空白保留）；连续 2n 个反斜杠后跟引号表示 n 个反斜杠并切换引号状态，
// 连续 2n+1 个反斜杠后跟引号表示 n 个反斜杠加一个字面引号。
func splitWindowsCommandLine(commandLine string) []string {
	var args []string
	var cur strings.Builder
	inArg := false
	inQuotes := false
	rs := []rune(commandLine)
	for i := 0; i < len(rs); i++ {
		r := rs[i]
		switch r {
		case ' ', '\t':
			if inQuotes {
				cur.WriteRune(r)
				inArg = true
				continue
			}
			if inArg {
				args = append(args, cur.String())
				cur.Reset()
				inArg = false
			}
		case '\\':
			j := i
			for j < len(rs) && rs[j] == '\\' {
				j++
			}
			slashes := j - i
			if j < len(rs) && rs[j] == '"' {
				cur.WriteString(strings.Repeat("\\", slashes/2))
				inArg = true
				if slashes%2 == 1 {
					cur.WriteRune('"')
				} else {
					inQuotes = !inQuotes
				}
				i = j
			} else {
				cur.WriteString(strings.Repeat("\\", slashes))
				inArg = true
				i = j - 1
			}
		case '"':
			inArg = true
			inQuotes = !inQuotes
		default:
			cur.WriteRune(r)
			inArg = true
		}
	}
	if inArg {
		args = append(args, cur.String())
	}
	return args
}
