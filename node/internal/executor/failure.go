package executor

import (
	"context"
	"errors"
	"net"
	"os"
	"syscall"

	"cma/node/internal/whitelist"
)

var ErrSSHHostUnknown = errors.New("SSH 主机指纹未确认，请在采集节点核对后重试")
var ErrSSHHostChanged = errors.New("SSH 主机指纹已变更，请核实主机身份")
var ErrAgentAddressMissing = errors.New("采集节点未启用 Agent 接入或缺少接入地址")

// FailureError 是带结构化原因码的错误（采集器在传输边界把库错误转换为原因码，
// 业务层只读取 FailureReason，不解析错误字符串）。
type FailureError struct {
	reason FailureReason
	err    error
}

func NewFailure(reason FailureReason, err error) error {
	return &FailureError{reason: reason, err: err}
}

func (e *FailureError) Error() string {
	if e.err != nil {
		return e.err.Error()
	}
	return string(e.reason)
}

func (e *FailureError) Unwrap() error { return e.err }

func (e *FailureError) FailureReason() FailureReason { return e.reason }

// CanonicalFailureReasons 返回 PRD D-08 的六类失败原因码。
func CanonicalFailureReasons() []FailureReason {
	return []FailureReason{
		ReasonCredentialInvalid,
		ReasonNetworkUnreachable,
		ReasonConnectTimeout,
		ReasonPermissionDenied,
		ReasonWinRMDisabled,
		ReasonOSUnsupported,
	}
}

// DefaultClassifier 结构化错误分类（T2-06）：只依据错误类型/原因码，不做错误字符串模糊匹配。
// 采集器返回的 ReasonedError 优先；其余按 context、net.Error、syscall、os.ErrPermission 分类。
type DefaultClassifier struct{}

func (DefaultClassifier) Classify(err error) FailureReason {
	if err == nil {
		return ""
	}
	var reasoned ReasonedError
	if errors.As(err, &reasoned) {
		return normalizeReason(reasoned.FailureReason())
	}
	switch {
	case errors.Is(err, whitelist.ErrDenied):
		return ReasonPermissionDenied
	case errors.Is(err, ErrUnsupportedMethod):
		return ReasonOSUnsupported
	case errors.Is(err, context.DeadlineExceeded):
		return ReasonConnectTimeout
	case errors.Is(err, context.Canceled):
		return ReasonCancelled
	case errors.Is(err, os.ErrPermission), errors.Is(err, syscall.EACCES), errors.Is(err, syscall.EPERM):
		return ReasonPermissionDenied
	case errors.Is(err, syscall.ENETUNREACH), errors.Is(err, syscall.EHOSTUNREACH),
		errors.Is(err, syscall.ECONNREFUSED), errors.Is(err, syscall.ECONNRESET):
		return ReasonNetworkUnreachable
	}
	var netErr net.Error
	if errors.As(err, &netErr) {
		if netErr.Timeout() {
			return ReasonConnectTimeout
		}
		return ReasonNetworkUnreachable
	}
	var dnsErr *net.DNSError
	if errors.As(err, &dnsErr) {
		return ReasonNetworkUnreachable
	}
	return ReasonUnknown
}

func normalizeReason(reason FailureReason) FailureReason {
	switch reason {
	case ReasonWhitelistDeniedLegacy:
		return ReasonPermissionDenied
	default:
		return reason
	}
}

// ReasonWhitelistDeniedLegacy 仅用于兼容历史内部错误值，统一归类为 permission_denied。
const ReasonWhitelistDeniedLegacy FailureReason = "whitelist_denied"
