package rclone

import (
	"bytes"
	"encoding/json"
	"fmt"
	"strconv"
	"strings"
	"time"
)

// Seconds 兼容 rclone JSON 中以秒为单位的数字（可能为 null 或字符串）。
type Seconds float64

// UnmarshalJSON 接受数字、数字字符串、带单位时长或 null。
func (s *Seconds) UnmarshalJSON(b []byte) error {
	b = bytes.TrimSpace(b)
	if len(b) == 0 || bytes.Equal(b, []byte("null")) {
		*s = 0
		return nil
	}
	if b[0] == '"' {
		var v string
		if err := json.Unmarshal(b, &v); err != nil {
			return err
		}
		if v == "" {
			*s = 0
			return nil
		}
		if f, err := strconv.ParseFloat(v, 64); err == nil {
			*s = Seconds(f)
			return nil
		}
		d, err := time.ParseDuration(v)
		if err != nil {
			return fmt.Errorf("rclone: 无法解析时长 %q: %w", v, err)
		}
		*s = Seconds(d.Seconds())
		return nil
	}
	var f float64
	if err := json.Unmarshal(b, &f); err != nil {
		return err
	}
	*s = Seconds(f)
	return nil
}

func (s Seconds) Duration() time.Duration {
	return time.Duration(float64(s) * float64(time.Second))
}

// Stats 对应 rclone --use-json-log 的 stats 对象与 rc /core/stats 返回的主要字段。
type Stats struct {
	Bytes            int64    `json:"bytes"`
	TotalBytes       int64    `json:"totalBytes"`
	Checks           int64    `json:"checks"`
	TotalChecks      int64    `json:"totalChecks"`
	Transfers        int64    `json:"transfers"`
	TotalTransfers   int64    `json:"totalTransfers"`
	Deletes          int64    `json:"deletes"`
	DeletedDirs      int64    `json:"deletedDirs"`
	Renames          int64    `json:"renames"`
	Listed           int64    `json:"listed"`
	Errors           int64    `json:"errors"`
	ElapsedTime      Seconds  `json:"elapsedTime"`
	ETA              *Seconds `json:"eta"`
	Speed            float64  `json:"speed"`
	TransferTime     Seconds  `json:"transferTime"`
	FatalError       bool     `json:"fatalError"`
	RetryError       bool     `json:"retryError"`
	ServerSideCopies int64    `json:"serverSideCopies"`
}

// Elapsed 返回已耗时。
func (s Stats) Elapsed() time.Duration { return s.ElapsedTime.Duration() }

// Percent 返回按字节计算的完成百分比（0-100）；总量为 0 时返回 0。
func (s Stats) Percent() float64 {
	if s.TotalBytes <= 0 {
		return 0
	}
	p := float64(s.Bytes) / float64(s.TotalBytes) * 100
	if p > 100 {
		return 100
	}
	if p < 0 {
		return 0
	}
	return p
}

// FormatStats 返回单行进度摘要（用于日志/上报）。
func FormatStats(s Stats) string {
	var b strings.Builder
	fmt.Fprintf(&b, "bytes=%d/%d (%.1f%%) transfers=%d/%d errors=%d",
		s.Bytes, s.TotalBytes, s.Percent(), s.Transfers, s.TotalTransfers, s.Errors)
	if s.Speed > 0 {
		fmt.Fprintf(&b, " speed=%.0fB/s", s.Speed)
	}
	if s.ETA != nil {
		fmt.Fprintf(&b, " eta=%s", s.ETA.Duration().Round(time.Millisecond))
	}
	return b.String()
}
