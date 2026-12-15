package cloud

import (
	"context"
	"errors"
	"net"
	"net/url"
	"strings"
	"time"
)

// DefaultMaxRetries 失败自动重试次数（PM 需求：失败自动重试 3 次，加上首次请求共最多 4 次）。
const DefaultMaxRetries = 3

// RetryPolicy 重试策略：指数退避，可重试错误判定。
type RetryPolicy struct {
	// MaxRetries 首次请求失败后的最大重试次数；0 表示不重试。
	MaxRetries  int
	BaseBackoff time.Duration
	MaxBackoff  time.Duration
	// Sleep 等待实现，默认按 ctx 等待；测试可注入。
	Sleep func(ctx context.Context, d time.Duration) error
	// OnRetry 每次重试前回调；error 与信息必须已脱敏。
	OnRetry func(attempt int, err error, wait time.Duration)
}

// DefaultRetryPolicy 默认重试策略：最多重试 3 次，初始 500ms，上限 8s。
func DefaultRetryPolicy() RetryPolicy {
	return RetryPolicy{
		MaxRetries:  DefaultMaxRetries,
		BaseBackoff: 500 * time.Millisecond,
		MaxBackoff:  8 * time.Second,
	}
}

// Backoff 返回第 attempt 次重试（从 1 开始）的等待时长。
func (p RetryPolicy) Backoff(attempt int) time.Duration {
	base := p.BaseBackoff
	if base <= 0 {
		base = 500 * time.Millisecond
	}
	maxBackoff := p.MaxBackoff
	if maxBackoff <= 0 {
		maxBackoff = 8 * time.Second
	}
	if attempt < 1 {
		attempt = 1
	}
	d := base
	for i := 1; i < attempt; i++ {
		if d >= maxBackoff/2 {
			return maxBackoff
		}
		d *= 2
	}
	if d > maxBackoff {
		return maxBackoff
	}
	return d
}

// Do 执行 op，可重试错误按指数退避重试，最多 MaxRetries 次。
func (p RetryPolicy) Do(ctx context.Context, op func(attempt int) error) error {
	maxRetries := p.MaxRetries
	if maxRetries < 0 {
		maxRetries = 0
	}
	sleep := p.Sleep
	if sleep == nil {
		sleep = sleepContext
	}
	var lastErr error
	for attempt := 0; attempt <= maxRetries; attempt++ {
		if err := ctx.Err(); err != nil {
			if lastErr != nil {
				return lastErr
			}
			return err
		}
		if lastErr = op(attempt); lastErr == nil {
			return nil
		}
		if attempt == maxRetries || !IsRetryable(lastErr) {
			return lastErr
		}
		wait := p.Backoff(attempt + 1)
		if p.OnRetry != nil {
			p.OnRetry(attempt+1, lastErr, wait)
		}
		if err := sleep(ctx, wait); err != nil {
			return lastErr
		}
	}
	return lastErr
}

// IsRetryable 判断错误是否可重试。
func IsRetryable(err error) bool {
	if err == nil {
		return false
	}
	if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
		return false
	}
	var apiErr *APIError
	if errors.As(err, &apiErr) {
		return apiErr.Retryable
	}
	// 网络层错误（连接重置、超时等）可重试。
	var urlErr *url.Error
	if errors.As(err, &urlErr) {
		return true
	}
	var netErr net.Error
	if errors.As(err, &netErr) {
		return true
	}
	var opErr *net.OpError
	return errors.As(err, &opErr)
}

// IsRetryableStatus 根据 HTTP 状态码判断是否可重试。
func IsRetryableStatus(status int) bool {
	switch status {
	case 408, 429, 500, 502, 503, 504:
		return true
	default:
		return false
	}
}

// IsThrottlingCode 判断错误码是否为限流类错误码（各云通用规则，配合状态码使用）。
func IsThrottlingCode(code string) bool {
	c := strings.ToLower(code)
	for _, kw := range []string{
		"throttl", "requestlimitexceeded", "ratelimit", "flowcontrol",
		"toomanyrequests", "too_many_requests", "limitexceeded.limitedaccess",
		"ces.0429", "common.0024", "metaoperationqpslimitexceeded",
		"totalqpslimitexceeded", "0004-00000302", "qpslimit",
	} {
		if strings.Contains(c, kw) {
			return true
		}
	}
	return false
}
