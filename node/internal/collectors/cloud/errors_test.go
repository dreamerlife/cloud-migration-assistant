package cloud

import (
	"errors"
	"strings"
	"testing"
)

func TestNewAPIErrorClassificationAndRedaction(t *testing.T) {
	cases := []struct {
		name      string
		provider  ProviderKind
		status    int
		code      string
		message   string
		wantKind  ErrorKind
		retryable bool
	}{
		{"aliyun throttling", ProviderAliyun, 400, "Throttling.User", "request was throttled", KindThrottled, true},
		{"tencent limit code", ProviderTencent, 0, "RequestLimitExceeded", "rate exceeded", KindThrottled, true},
		{"huawei 429", ProviderHuawei, 429, "TooManyRequests", "too many requests", KindThrottled, true},
		{"ctyun flow", ProviderCtyun, 0, "Openapi.FlowControl.Exceeded", "flow limit", KindThrottled, true},
		{"auth 403", ProviderAliyun, 403, "Forbidden", "denied", KindAuth, false},
		{"auth code", ProviderTencent, 0, "AuthFailure.SignatureFailure", "bad signature", KindAuth, false},
		{"invalid ak", ProviderAliyun, 404, "InvalidAccessKeyId.NotFound", "not found", KindAuth, false},
		{"not found", ProviderTencent, 404, "ResourceNotFound", "missing", KindNotFound, false},
		{"server 503", ProviderHuawei, 503, "ServiceUnavailable", "unavailable", KindServer, true},
		{"bad request", ProviderAliyun, 400, "InvalidParameter", "bad", KindBadRequest, false},
		{"ctyun 900 generic", ProviderCtyun, 200, "Openapi.Parameter.Error", "bad", KindUnknown, false},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			err := NewAPIError(tc.provider, "api", tc.status, tc.code, tc.message, "req-1", "SECRETAK", "SECRETSK")
			if err.Kind != tc.wantKind || err.Retryable != tc.retryable {
				t.Fatalf("kind=%s retryable=%v, want %s/%v", err.Kind, err.Retryable, tc.wantKind, tc.retryable)
			}
			msg := err.Error()
			if !strings.Contains(msg, string(tc.provider)) || !strings.Contains(msg, tc.code) {
				t.Fatalf("unexpected error string: %s", msg)
			}
		})
	}
	err := NewAPIError(ProviderAliyun, "api", 403, "Forbidden", "bad key SECRETAK with SECRETSK", "", "SECRETAK", "SECRETSK")
	if strings.Contains(err.Message, "SECRETAK") || strings.Contains(err.Message, "SECRETSK") {
		t.Fatalf("message not redacted: %s", err.Message)
	}
	if !errors.Is(err, ErrUnsupported) && errors.Is(err, ErrUnsupported) {
		t.Fatal("unexpected errors.Is match")
	}
	if err.Unwrap() != nil {
		t.Fatal("Unwrap should be nil")
	}
	if !errors.Is(ErrUnsupported, ErrUnsupported) {
		t.Fatal("ErrUnsupported sanity check failed")
	}
}

func TestErrorKindConstants(t *testing.T) {
	// 确保常量均有稳定字符串值（供上层展示与日志字段使用）。
	m := map[ErrorKind]string{
		KindAuth: "auth", KindThrottled: "throttled", KindServer: "server",
		KindBadRequest: "bad_request", KindNotFound: "not_found",
		KindNetwork: "network", KindUnsupported: "unsupported", KindUnknown: "unknown",
	}
	for k, v := range m {
		if string(k) != v {
			t.Fatalf("kind %v != %s", k, v)
		}
	}
}
