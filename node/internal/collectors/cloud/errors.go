package cloud

import (
	"errors"
	"fmt"
	"strings"
)

// ErrorKind 错误分类，供上层区分权限、限流、服务端与参数问题。
type ErrorKind string

// 错误分类枚举。
const (
	KindAuth        ErrorKind = "auth"
	KindThrottled   ErrorKind = "throttled"
	KindServer      ErrorKind = "server"
	KindBadRequest  ErrorKind = "bad_request"
	KindNotFound    ErrorKind = "not_found"
	KindNetwork     ErrorKind = "network"
	KindUnsupported ErrorKind = "unsupported"
	KindUnknown     ErrorKind = "unknown"
)

// APIError 统一云 API 错误；Message 已脱敏，不包含凭据。
type APIError struct {
	Provider   ProviderKind `json:"provider"`
	API        string       `json:"api"`
	Status     int          `json:"status,omitempty"`
	Code       string       `json:"code,omitempty"`
	Message    string       `json:"message,omitempty"`
	RequestID  string       `json:"request_id,omitempty"`
	Kind       ErrorKind    `json:"kind"`
	Retryable  bool         `json:"retryable"`
	rawMessage string
}

func (e *APIError) Error() string {
	parts := []string{fmt.Sprintf("cloud %s %s", e.Provider, e.API)}
	if e.Status != 0 {
		parts = append(parts, fmt.Sprintf("status=%d", e.Status))
	}
	if e.Code != "" {
		parts = append(parts, "code="+e.Code)
	}
	if e.Message != "" {
		parts = append(parts, "message="+e.Message)
	}
	if e.RequestID != "" {
		parts = append(parts, "request_id="+e.RequestID)
	}
	return strings.Join(parts, " ")
}

// Unwrap 支持 errors.Is/As 链。
func (e *APIError) Unwrap() error { return nil }

// ErrUnsupported 表示该云或该接口不支持本项能力。
var ErrUnsupported = errors.New("cloud: capability not supported")

// NewNetworkError 将网络层错误包装为可重试的 APIError，并脱敏消息。
func NewNetworkError(provider ProviderKind, api string, err error, secrets ...string) *APIError {
	msg := ""
	if err != nil {
		msg = err.Error()
	}
	return &APIError{
		Provider:  provider,
		API:       api,
		Code:      "NetworkError",
		Message:   Redact(msg, secrets...),
		Kind:      KindNetwork,
		Retryable: true,
	}
}

// NewAPIError 根据状态码与错误码分类并脱敏消息。
func NewAPIError(provider ProviderKind, api string, status int, code, message, requestID string, secrets ...string) *APIError {
	msg := Redact(message, secrets...)
	kind, retryable := classify(provider, status, code, msg)
	return &APIError{
		Provider:   provider,
		API:        api,
		Status:     status,
		Code:       code,
		Message:    msg,
		RequestID:  requestID,
		Kind:       kind,
		Retryable:  retryable,
		rawMessage: message,
	}
}

func classify(provider ProviderKind, status int, code, message string) (ErrorKind, bool) {
	lowerCode := strings.ToLower(code)
	lowerMsg := strings.ToLower(message)
	if status == 429 || IsThrottlingCode(code) || IsThrottlingCode(message) ||
		strings.Contains(lowerMsg, "too many requests") || strings.Contains(lowerMsg, "throttl") {
		return KindThrottled, true
	}
	if status == 401 || status == 403 ||
		strings.Contains(lowerCode, "accessdenied") ||
		strings.Contains(lowerCode, "invalidaccesskey") ||
		strings.Contains(lowerCode, "signaturedoesnotmatch") ||
		strings.Contains(lowerCode, "authfailure") ||
		strings.Contains(lowerCode, "forbidden") ||
		strings.Contains(lowerCode, "notauthorized") ||
		strings.Contains(lowerCode, "unauthorized") {
		return KindAuth, false
	}
	if status == 404 || strings.Contains(lowerCode, "notfound") || strings.Contains(lowerCode, "nosuchbucket") {
		return KindNotFound, false
	}
	if IsRetryableStatus(status) || status >= 500 ||
		strings.Contains(lowerCode, "internalerror") ||
		strings.Contains(lowerCode, "serviceunavailable") {
		return KindServer, true
	}
	if status >= 400 && status < 500 {
		return KindBadRequest, false
	}
	if provider == ProviderCtyun {
		// 天翼云通过 statusCode=900 返回业务错误，部分流控错误没有 HTTP 4xx。
		if strings.Contains(lowerCode, "flow") || strings.Contains(lowerCode, "limit") {
			return KindThrottled, true
		}
	}
	return KindUnknown, false
}
