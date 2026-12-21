package cloud

import (
	"fmt"
	"regexp"
	"strings"
)

// RedactedPlaceholder 脱敏后的占位符。
const RedactedPlaceholder = "***REDACTED***"

var (
	// Authorization / Signature / token 等敏感字段模式。
	sensitivePatterns = []*regexp.Regexp{
		regexp.MustCompile(`(?i)(signature=)[A-Za-z0-9+/=_-]+`),
		regexp.MustCompile(`(?i)(accesskeyid=)[^&\s"']+`),
		regexp.MustCompile(`(?i)(accesskeysecret=)[^&\s"']+`),
		regexp.MustCompile(`(?i)(securitytoken=)[^&\s"']+`),
		regexp.MustCompile(`(?i)(eop-authorization:\s*)[^\r\n]+`),
		regexp.MustCompile(`(?i)(authorization:\s*)[^\r\n]+`),
		regexp.MustCompile(`(?i)(x-amz-security-token:\s*)[^\r\n]+`),
		regexp.MustCompile(`(?i)(x-auth-token:\s*)[^\r\n]+`),
		regexp.MustCompile(`(?i)(x-auth-token=)[^&\s"\x27]+`),
	}
)

// Redact 将给定密钥以及常见的签名/令牌字段替换为占位符。
func Redact(text string, secrets ...string) string {
	if text == "" {
		return text
	}
	out := text
	for _, s := range secrets {
		if s == "" {
			continue
		}
		out = strings.ReplaceAll(out, s, RedactedPlaceholder)
	}
	for _, re := range sensitivePatterns {
		out = re.ReplaceAllString(out, "${1}"+RedactedPlaceholder)
	}
	return out
}

// SafeLogger 包装日志函数，输出前统一脱敏，确保日志不含 AccessKey/SecretKey。
type SafeLogger struct {
	logf    func(format string, args ...any)
	secrets []string
}

// NewSafeLogger 创建脱敏日志器；secrets 通常为 AccessKey 与 SecretKey。
func NewSafeLogger(logf func(format string, args ...any), secrets ...string) *SafeLogger {
	if logf == nil {
		logf = func(string, ...any) {}
	}
	filtered := make([]string, 0, len(secrets))
	for _, s := range secrets {
		if s != "" {
			filtered = append(filtered, s)
		}
	}
	return &SafeLogger{logf: logf, secrets: filtered}
}

// Logf 脱敏后输出日志。
func (l *SafeLogger) Logf(format string, args ...any) {
	if l == nil {
		return
	}
	msg := Redact(format, l.secrets...)
	if len(args) > 0 {
		msg = Redact(fmt.Sprintf(format, args...), l.secrets...)
	}
	l.logf("%s", msg)
}

// RedactArgs 返回脱敏后的参数，供上层日志使用。
func (l *SafeLogger) RedactArgs(args ...any) string {
	parts := make([]string, 0, len(args))
	for _, a := range args {
		parts = append(parts, Redact(fmt.Sprint(a), l.secrets...))
	}
	return strings.Join(parts, " ")
}

// NewCredentialsLogger 为指定凭据创建脱敏日志器。
func NewCredentialsLogger(logf func(format string, args ...any), creds Credentials) *SafeLogger {
	return NewSafeLogger(logf, creds.AccessKey, creds.SecretKey)
}
