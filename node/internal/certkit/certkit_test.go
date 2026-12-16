package certkit

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// newTestCA 生成测试 CA 与由其签发的证书。
func newTestCA(t *testing.T) (caCert *x509.Certificate, caKey *ecdsa.PrivateKey, caPEM []byte) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tmpl := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "test-ca"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(24 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, tmpl, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return cert, key, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
}

func TestGenerateKeyAndCreateCSR(t *testing.T) {
	key, err := GenerateKey()
	if err != nil {
		t.Fatal(err)
	}
	if key.Curve != elliptic.P256() {
		t.Fatalf("curve = %v, want P-256", key.Curve)
	}
	csrPEM, err := CreateCSR(key, "node-1")
	if err != nil {
		t.Fatal(err)
	}
	block, _ := pem.Decode([]byte(csrPEM))
	if block == nil || block.Type != "CERTIFICATE REQUEST" {
		t.Fatalf("unexpected pem block: %+v", block)
	}
	csr, err := x509.ParseCertificateRequest(block.Bytes)
	if err != nil {
		t.Fatal(err)
	}
	if err := csr.CheckSignature(); err != nil {
		t.Fatalf("csr signature invalid: %v", err)
	}
	if csr.Subject.CommonName != "node-1" {
		t.Fatalf("csr CN = %q, want node-1", csr.Subject.CommonName)
	}
	if _, err := CreateCSR(nil, "node-1"); err == nil {
		t.Fatal("expected error for nil signer")
	}
}

func TestEncodeKeyRoundTrip(t *testing.T) {
	key, err := GenerateKey()
	if err != nil {
		t.Fatal(err)
	}
	keyPEM, err := EncodeKey(key)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(string(keyPEM), "-----BEGIN EC PRIVATE KEY-----") {
		t.Fatalf("unexpected pem header: %s", firstLine(keyPEM))
	}
	loaded, err := tls.X509KeyPair(nil, keyPEM)
	if err == nil {
		t.Fatalf("expected error without certificate, got %+v", loaded)
	}
	if _, err := EncodeKey(nil); err == nil {
		t.Fatal("expected error for nil key")
	}
}

func TestParseCertificates(t *testing.T) {
	caCert, caKey, caPEM := newTestCA(t)
	certs, err := ParseCertificates(caPEM)
	if err != nil {
		t.Fatal(err)
	}
	if len(certs) != 1 || !certs[0].Equal(caCert) {
		t.Fatalf("unexpected parsed certificates: %d", len(certs))
	}
	if _, err := ParseCertificates([]byte("not pem")); err == nil {
		t.Fatal("expected error for non-pem data")
	}
	if _, err := ParseCertificate([]byte("not pem")); err == nil {
		t.Fatal("expected error for non-pem data")
	}
	_ = caKey
}

func TestCertificateNotAfter(t *testing.T) {
	_, _, caPEM := newTestCA(t)
	notAfter, err := CertificateNotAfter(caPEM)
	if err != nil {
		t.Fatal(err)
	}
	if !notAfter.After(time.Now()) {
		t.Fatalf("notAfter = %s, want future", notAfter)
	}
	if _, err := CertificateNotAfter([]byte("not pem")); err == nil {
		t.Fatal("expected error for non-pem data")
	}
}

func TestMergeCaPem(t *testing.T) {
	_, _, caA := newTestCA(t)
	_, _, caB := newTestCA(t)

	merged, added, err := MergeCaPem(caA, caB)
	if err != nil {
		t.Fatal(err)
	}
	if !added {
		t.Fatal("expected added=true when merging a new ca")
	}
	certs, err := ParseCertificates(merged)
	if err != nil {
		t.Fatal(err)
	}
	if len(certs) != 2 {
		t.Fatalf("merged chain has %d certificates, want 2", len(certs))
	}

	// 重复合并同一张 CA 不应新增。
	again, added, err := MergeCaPem(merged, caA)
	if err != nil {
		t.Fatal(err)
	}
	if added {
		t.Fatal("expected added=false for duplicate certificate")
	}
	if len(again) != len(merged) {
		t.Fatalf("duplicate merge changed length: %d vs %d", len(again), len(merged))
	}

	if _, _, err := MergeCaPem(nil, []byte("not pem")); err == nil {
		t.Fatal("expected error when no certificate present")
	}
}

func TestWriteFileAtomic(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "node.key")
	if err := WriteFileAtomic(path, []byte("first"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := WriteFileAtomic(path, []byte("second"), 0o600); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if string(data) != "second" {
		t.Fatalf("content = %q, want second", data)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("perm = %v, want 0600", info.Mode().Perm())
	}
	// 目录内不应留下临时文件。
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 1 {
		t.Fatalf("directory has %d entries, want 1", len(entries))
	}
	if err := WriteFileAtomic("", []byte("x"), 0o600); err == nil {
		t.Fatal("expected error for empty path")
	}
	if err := WriteFileAtomic(filepath.Join(dir, "missing", "f"), []byte("x"), 0o600); err == nil {
		t.Fatal("expected error for missing directory")
	}
}

func TestWriteKeyPair(t *testing.T) {
	caCert, caKey, _ := newTestCA(t)
	dir := t.TempDir()
	certFile := filepath.Join(dir, "node.crt")
	keyFile := filepath.Join(dir, "node.key")

	key, err := GenerateKey()
	if err != nil {
		t.Fatal(err)
	}
	der, err := x509.CreateCertificate(rand.Reader, &x509.Certificate{
		SerialNumber: big.NewInt(2),
		Subject:      pkix.Name{CommonName: "node-1"},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(24 * time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
	}, caCert, &key.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	keyPEM, err := EncodeKey(key)
	if err != nil {
		t.Fatal(err)
	}

	if err := WriteKeyPair(certFile, keyFile, certPEM, keyPEM); err != nil {
		t.Fatal(err)
	}
	if _, err := tls.LoadX509KeyPair(certFile, keyFile); err != nil {
		t.Fatalf("written pair is unusable: %v", err)
	}

	// 证书与私钥不配对时必须拒绝，且不改动磁盘。
	otherKey, err := GenerateKey()
	if err != nil {
		t.Fatal(err)
	}
	otherKeyPEM, err := EncodeKey(otherKey)
	if err != nil {
		t.Fatal(err)
	}
	before, err := os.ReadFile(keyFile)
	if err != nil {
		t.Fatal(err)
	}
	if err := WriteKeyPair(certFile, keyFile, certPEM, otherKeyPEM); err == nil {
		t.Fatal("expected mismatch error")
	}
	after, err := os.ReadFile(keyFile)
	if err != nil {
		t.Fatal(err)
	}
	if string(before) != string(after) {
		t.Fatal("key file must stay unchanged when pair validation fails")
	}

	if err := WriteKeyPair("", keyFile, certPEM, keyPEM); err == nil {
		t.Fatal("expected error for empty certificate path")
	}
	if err := WriteKeyPair(certFile, "", certPEM, keyPEM); err == nil {
		t.Fatal("expected error for empty key path")
	}
}

func firstLine(data []byte) string {
	if idx := strings.IndexByte(string(data), '\n'); idx >= 0 {
		return string(data[:idx])
	}
	return string(data)
}
