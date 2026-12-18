package vault

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"testing"
)

func TestStorePutGetPersistDelete(t *testing.T) {
	dir := t.TempDir()
	s, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	secret := []byte("readonly-password-01")
	if err := s.Put("prod-ssh", secret); err != nil {
		t.Fatal(err)
	}
	got, err := s.Get("prod-ssh")
	if err != nil || string(got) != string(secret) {
		t.Fatalf("get: %q %v", got, err)
	}
	if !s.Has("prod-ssh") {
		t.Fatal("expected credential to exist")
	}

	// 磁盘上只有密文，不出现明文；主密钥与密文文件权限均为 0600
	raw, err := os.ReadFile(filepath.Join(dir, entriesFile))
	if err != nil {
		t.Fatal(err)
	}
	if string(raw) == "" || containsBytes(raw, secret) {
		t.Fatalf("credential plaintext leaked to disk: %s", raw)
	}
	assertMode(t, filepath.Join(dir, masterKeyFile), 0o600)
	assertMode(t, filepath.Join(dir, entriesFile), 0o600)
	assertMode(t, dir, 0o700)

	// 重新打开后仍可解密（持久化）
	reopened, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	got, err = reopened.Get("prod-ssh")
	if err != nil || string(got) != string(secret) {
		t.Fatalf("reopen get: %q %v", got, err)
	}

	if err := reopened.Delete("prod-ssh"); err != nil {
		t.Fatal(err)
	}
	if reopened.Has("prod-ssh") {
		t.Fatal("credential should be deleted")
	}
	if _, err := reopened.Get("prod-ssh"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("expected ErrNotFound, got %v", err)
	}
	if err := reopened.Delete("prod-ssh"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("second delete: %v", err)
	}
}

func TestStoreUpdateAndList(t *testing.T) {
	s, err := OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Put("b", []byte("one")); err != nil {
		t.Fatal(err)
	}
	if err := s.Put("a", []byte("two")); err != nil {
		t.Fatal(err)
	}
	if err := s.Put("b", []byte("three")); err != nil {
		t.Fatal(err)
	}
	got, err := s.Get("b")
	if err != nil || string(got) != "three" {
		t.Fatalf("update: %q %v", got, err)
	}
	aliases := s.List()
	if len(aliases) != 2 || aliases[0] != "a" || aliases[1] != "b" {
		t.Fatalf("list: %v", aliases)
	}
}

func TestStoreWrongMasterKeyFailsToOpenCredential(t *testing.T) {
	dir := t.TempDir()
	s, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Put("prod-ssh", []byte("secret-value")); err != nil {
		t.Fatal(err)
	}
	copied, err := os.ReadFile(filepath.Join(dir, entriesFile))
	if err != nil {
		t.Fatal(err)
	}

	otherDir := t.TempDir()
	if _, err := OpenStore(otherDir); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(otherDir, entriesFile), copied, 0o600); err != nil {
		t.Fatal(err)
	}
	other, err := OpenStore(otherDir)
	if err != nil {
		t.Fatalf("open with different key should load ciphertext: %v", err)
	}
	if _, err := other.Get("prod-ssh"); err == nil {
		t.Fatal("expected decryption failure with wrong master key")
	}
}

func TestStoreCorruptedCiphertextFails(t *testing.T) {
	dir := t.TempDir()
	s, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Put("prod-ssh", []byte("secret-value")); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, entriesFile)
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var doc storeDocument
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	sealed, err := base64.StdEncoding.DecodeString(doc.Entries["prod-ssh"])
	if err != nil {
		t.Fatal(err)
	}
	sealed[len(sealed)-1] ^= 0xff
	doc.Entries["prod-ssh"] = base64.StdEncoding.EncodeToString(sealed)
	corrupted, err := json.Marshal(doc)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, corrupted, 0o600); err != nil {
		t.Fatal(err)
	}
	reopened, err := OpenStore(dir)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := reopened.Get("prod-ssh"); err == nil {
		t.Fatal("expected authentication failure for corrupted ciphertext")
	}

	// 非法 base64 / 截断密文
	if err := os.WriteFile(path, []byte(`{"version":1,"entries":{"prod-ssh":"***"}}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := OpenStore(dir); err == nil {
		t.Fatal("expected parse failure for invalid base64")
	}
}

func TestStoreTightensExistingKeyPermissions(t *testing.T) {
	dir := t.TempDir()
	keyPath := filepath.Join(dir, masterKeyFile)
	if err := os.WriteFile(keyPath, make([]byte, 32), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := OpenStore(dir); err != nil {
		t.Fatal(err)
	}
	assertMode(t, keyPath, 0o600)
}

func assertMode(t *testing.T, path string, want os.FileMode) {
	t.Helper()
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != want {
		t.Fatalf("%s mode = %o, want %o", path, info.Mode().Perm(), want)
	}
}

func containsBytes(haystack, needle []byte) bool {
	if len(needle) == 0 || len(haystack) < len(needle) {
		return false
	}
	for i := 0; i+len(needle) <= len(haystack); i++ {
		match := true
		for j := range needle {
			if haystack[i+j] != needle[j] {
				match = false
				break
			}
		}
		if match {
			return true
		}
	}
	return false
}
