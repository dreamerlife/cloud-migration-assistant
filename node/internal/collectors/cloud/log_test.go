package cloud

import (
	"strings"
	"testing"
)

func TestRedactSecretsAndHeaders(t *testing.T) {
	text := "ak=AK12345 sk=SK67890 Authorization: OSS AK12345:Signature=abc+/= Eop-Authorization: AK12345 Headers=ctyun-eop-request-id;eop-date Signature=xyz== accessKeyId=AK12345&securityToken=TOKEN1"
	out := Redact(text, "AK12345", "SK67890")
	for _, secret := range []string{"AK12345", "SK67890", "TOKEN1", "abc+/=", "xyz=="} {
		if strings.Contains(out, secret) {
			t.Fatalf("secret %q leaked in %q", secret, out)
		}
	}
	if !strings.Contains(out, RedactedPlaceholder) {
		t.Fatal("expected placeholder")
	}
	if Redact("", "x") != "" {
		t.Fatal("empty text should stay empty")
	}
}

func TestSafeLoggerMasksSecrets(t *testing.T) {
	var logs []string
	l := NewCredentialsLogger(func(format string, args ...any) {
		logs = append(logs, format)
	}, Credentials{AccessKey: "AKLOGSECRET", SecretKey: "SKLOGSECRET"})
	l.Logf("calling with ak=%s sk=%s", "AKLOGSECRET", "SKLOGSECRET")
	l.Logf("static AKLOGSECRET Signature=abcdef")
	args := l.RedactArgs("AKLOGSECRET", "SKLOGSECRET", "ok")
	joined := strings.Join(logs, "\n") + args
	if strings.Contains(joined, "AKLOGSECRET") || strings.Contains(joined, "SKLOGSECRET") || strings.Contains(joined, "abcdef") {
		t.Fatalf("secret leaked: %s", joined)
	}
	var nilLogger *SafeLogger
	nilLogger.Logf("no panic")
	empty := NewSafeLogger(nil)
	empty.Logf("noop")
	plain := NewSafeLogger(func(string, ...any) {})
	if plain.Logf("x %d", 1); false {
		t.Fatal("unreachable")
	}
	if got := plain.RedactArgs("Signature=zzz"); strings.Contains(got, "zzz") {
		t.Fatalf("expected redacted args, got %s", got)
	}
}
