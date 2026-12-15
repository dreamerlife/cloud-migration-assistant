package cloud

import (
	"context"
	"errors"
	"net"
	"net/url"
	"testing"
	"time"
)

func TestRetryPolicyDoSucceedsAfterRetries(t *testing.T) {
	var waits []time.Duration
	var attempts []int
	p := RetryPolicy{
		MaxRetries:  3,
		BaseBackoff: 100 * time.Millisecond,
		MaxBackoff:  250 * time.Millisecond,
		Sleep: func(ctx context.Context, d time.Duration) error {
			waits = append(waits, d)
			return nil
		},
		OnRetry: func(attempt int, err error, wait time.Duration) {
			attempts = append(attempts, attempt)
		},
	}
	failures := 3
	err := p.Do(context.Background(), func(attempt int) error {
		if failures > 0 {
			failures--
			return NewAPIError(ProviderTencent, "cvm.DescribeInstances", 429, "RequestLimitExceeded", "too many", "")
		}
		return nil
	})
	if err != nil {
		t.Fatalf("expected success, got %v", err)
	}
	if len(waits) != 3 {
		t.Fatalf("expected 3 retries, got %v", waits)
	}
	want := []time.Duration{100 * time.Millisecond, 200 * time.Millisecond, 250 * time.Millisecond}
	for i := range want {
		if waits[i] != want[i] {
			t.Fatalf("wait[%d]=%v want %v", i, waits[i], want[i])
		}
	}
	if len(attempts) != 3 || attempts[0] != 1 || attempts[2] != 3 {
		t.Fatalf("unexpected OnRetry attempts: %v", attempts)
	}
}

func TestRetryPolicyStopsOnNonRetryable(t *testing.T) {
	calls := 0
	p := RetryPolicy{MaxRetries: 3, Sleep: func(context.Context, time.Duration) error {
		t.Fatal("should not sleep for non-retryable")
		return nil
	}}
	err := p.Do(context.Background(), func(int) error {
		calls++
		return NewAPIError(ProviderAliyun, "ecs.DescribeInstances", 403, "Forbidden", "denied", "")
	})
	if err == nil || calls != 1 {
		t.Fatalf("expected single call and error, calls=%d err=%v", calls, err)
	}
}

func TestRetryPolicyGivesUpAfterMaxRetries(t *testing.T) {
	calls := 0
	p := RetryPolicy{MaxRetries: 2, BaseBackoff: time.Millisecond, Sleep: func(context.Context, time.Duration) error { return nil }}
	err := p.Do(context.Background(), func(int) error {
		calls++
		return &url.Error{Op: "Get", URL: "https://example.com", Err: errors.New("boom")}
	})
	if err == nil || calls != 3 {
		t.Fatalf("expected 3 total calls, calls=%d err=%v", calls, err)
	}
}

func TestRetryPolicyContextAndZeroValues(t *testing.T) {
	p := RetryPolicy{MaxRetries: -1}
	if got := p.Backoff(1); got != 500*time.Millisecond {
		t.Fatalf("default backoff mismatch: %v", got)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	calls := 0
	err := p.Do(ctx, func(int) error {
		calls++
		return nil
	})
	if !errors.Is(err, context.Canceled) || calls != 0 {
		t.Fatalf("expected immediate context error, calls=%d err=%v", calls, err)
	}

	// 第一次失败后 ctx 取消，返回最后一次错误。
	ctx2, cancel2 := context.WithCancel(context.Background())
	p2 := RetryPolicy{MaxRetries: 1, Sleep: func(ctx context.Context, _ time.Duration) error {
		cancel2()
		return ctx.Err()
	}}
	lastErr := NewAPIError(ProviderAliyun, "ecs", 500, "InternalError", "boom", "")
	err = p2.Do(ctx2, func(int) error { return lastErr })
	if !errors.Is(err, lastErr) {
		t.Fatalf("expected last error, got %v", err)
	}

	if got := DefaultRetryPolicy(); got.MaxRetries != 3 || got.BaseBackoff != 500*time.Millisecond {
		t.Fatalf("unexpected default retry: %+v", got)
	}
	if got := NormalizeRetry(RetryPolicy{}); got.MaxRetries != 3 {
		t.Fatal("zero retry policy should normalize to default")
	}
	if got := NormalizeRetry(RetryPolicy{MaxRetries: 0, Sleep: func(context.Context, time.Duration) error { return nil }}); got.MaxRetries != 0 {
		t.Fatal("explicit zero retry policy should be preserved")
	}
}

func TestIsRetryableAndClassification(t *testing.T) {
	cases := []struct {
		name string
		err  error
		want bool
	}{
		{"nil", nil, false},
		{"context canceled", context.Canceled, false},
		{"deadline", context.DeadlineExceeded, false},
		{"api retryable", NewAPIError(ProviderAliyun, "a", 429, "Throttling", "slow", ""), true},
		{"api nonretryable", NewAPIError(ProviderAliyun, "a", 400, "InvalidParameter", "bad", ""), false},
		{"network op", &net.OpError{Op: "dial", Err: errors.New("refused")}, true},
		{"net timeout", timeoutErr{}, true},
		{"url error", &url.Error{Op: "Get", Err: errors.New("x")}, true},
		{"plain", errors.New("plain"), false},
	}
	for _, tc := range cases {
		if got := IsRetryable(tc.err); got != tc.want {
			t.Errorf("%s: got %v want %v", tc.name, got, tc.want)
		}
	}
	if !IsRetryableStatus(429) || !IsRetryableStatus(503) || IsRetryableStatus(400) {
		t.Fatal("IsRetryableStatus mismatch")
	}
	for _, code := range []string{"Throttling", "RequestLimitExceeded", "ces.0429", "Common.0024", "MetaOperationQpsLimitExceeded", "Openapi.FlowControl.Error"} {
		if !IsThrottlingCode(code) {
			t.Errorf("expected throttling code for %s", code)
		}
	}
	if IsThrottlingCode("InvalidParameter") {
		t.Fatal("InvalidParameter should not be throttling")
	}
}

type timeoutErr struct{}

func (timeoutErr) Error() string   { return "timeout" }
func (timeoutErr) Timeout() bool   { return true }
func (timeoutErr) Temporary() bool { return true }
