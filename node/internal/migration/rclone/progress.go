package rclone

import (
	"bufio"
	"bytes"
	"encoding/json"
	"io"
	"strings"
)

// LogLine 是 rclone --use-json-log 输出的一行日志。
type LogLine struct {
	Time   string `json:"time"`
	Level  string `json:"level"`
	Msg    string `json:"msg"`
	Object string `json:"object"`
	Stats  *Stats `json:"stats"`
	Source string `json:"source"`
}

// ParseLogLine 解析单行 JSON 日志。
func ParseLogLine(line []byte) (LogLine, error) {
	var l LogLine
	err := json.Unmarshal(bytes.TrimSpace(line), &l)
	return l, err
}

// ErrorEvent 记录日志中的错误/警告事件。
type ErrorEvent struct {
	Level   string
	Object  string
	Message string
}

// ProgressTracker 累积解析 rclone JSON 日志的进度统计与错误事件。
type ProgressTracker struct {
	Latest  Stats
	Events  []ErrorEvent
	Lines   int
	Skipped int

	// OnStats 在每次解析到带 stats 的日志行时回调（可选）。
	OnStats func(Stats)
}

// NewProgressTracker 创建进度跟踪器。
func NewProgressTracker() *ProgressTracker {
	return &ProgressTracker{}
}

// Feed 从 r 逐行读取日志。
func (p *ProgressTracker) Feed(r io.Reader) error {
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for sc.Scan() {
		p.feedLine(sc.Bytes())
	}
	return sc.Err()
}

// FeedBytes 解析一段日志字节。
func (p *ProgressTracker) FeedBytes(b []byte) error {
	return p.Feed(bytes.NewReader(b))
}

func (p *ProgressTracker) feedLine(line []byte) {
	trimmed := bytes.TrimSpace(line)
	if len(trimmed) == 0 {
		return
	}
	p.Lines++
	l, err := ParseLogLine(trimmed)
	if err != nil {
		p.Skipped++
		return
	}
	if l.Stats != nil {
		p.Latest = *l.Stats
		if p.OnStats != nil {
			p.OnStats(*l.Stats)
		}
	}
	level := strings.ToLower(l.Level)
	if level == "error" || level == "warning" || level == "critical" {
		p.Events = append(p.Events, ErrorEvent{Level: level, Object: l.Object, Message: l.Msg})
	}
}

// ErrorMessages 返回所有错误/警告事件的简要描述。
func (p *ProgressTracker) ErrorMessages() []string {
	out := make([]string, 0, len(p.Events))
	for _, e := range p.Events {
		msg := e.Level + ": " + e.Message
		if e.Object != "" {
			msg = e.Level + ": " + e.Object + ": " + e.Message
		}
		out = append(out, msg)
	}
	return out
}
