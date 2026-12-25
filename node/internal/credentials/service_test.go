package credentials

import (
	"encoding/json"
	"errors"
	"testing"

	nodev1 "cma/node/internal/pb/nodev1"
	"cma/node/internal/vault"
)

func newService(t *testing.T) (*Service, *vault.Store) {
	t.Helper()
	store, err := vault.OpenStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	return NewService(store), store
}

func TestDelayedDeleteCannotRemoveReplacement(t *testing.T) {
	svc, _ := newService(t)
	for _, version := range []string{"v1", "v2"} {
		resp := svc.storeCredential(&nodev1.CredentialStoreRequest{
			Alias: "alias", Type: "ssh_password", Secret: []byte("fixture"), CredentialVersion: version,
		})
		if !resp.GetOk() || resp.GetStoredVersion() != version {
			t.Fatal("store failed")
		}
	}
	for _, version := range []string{"", "v1"} {
		resp := svc.deleteCredential(&nodev1.CredentialDeleteRequest{Alias: "alias", ExpectedVersion: version})
		if resp.GetOk() {
			t.Fatal("stale delete accepted")
		}
	}
	if current, err := svc.Lookup("alias"); err != nil || current.Version != "v2" {
		t.Fatal("replacement was removed")
	}
	for range 2 {
		resp := svc.deleteCredential(&nodev1.CredentialDeleteRequest{Alias: "alias", ExpectedVersion: "v2"})
		if !resp.GetOk() {
			t.Fatal("matching or repeated delete failed")
		}
	}
}

func TestHandleStoreAndDeleteCredential(t *testing.T) {
	svc, store := newService(t)
	msg := &nodev1.ConsoleMessage{
		Body: &nodev1.ConsoleMessage_CredentialStoreRequest{
			CredentialStoreRequest: &nodev1.CredentialStoreRequest{
				RequestId:  "req-1",
				Alias:      "prod-ssh",
				Type:       "ssh_key",
				Username:   "readonly",
				Secret:     []byte("-----BEGIN PRIVATE KEY-----marker-secret"),
				Passphrase: "pass-1",
				AutoDelete: true,
			},
		},
	}
	out := svc.Handle(msg)
	if out == nil {
		t.Fatal("expected response message")
	}
	resp := out.GetCredentialResponse()
	if resp == nil || !resp.GetOk() || resp.GetRequestId() != "req-1" || resp.GetAlias() != "prod-ssh" ||
		resp.GetAction() != "store" {
		t.Fatalf("unexpected store response: %+v", resp)
	}

	raw, err := store.Get("prod-ssh")
	if err != nil {
		t.Fatal(err)
	}
	var p payload
	if err := json.Unmarshal(raw, &p); err != nil {
		t.Fatal(err)
	}
	if p.Type != "ssh_key" || p.Username != "readonly" || string(p.Secret) != "-----BEGIN PRIVATE KEY-----marker-secret" ||
		p.Passphrase != "pass-1" || !p.AutoDelete {
		t.Fatalf("unexpected stored payload: %+v", p)
	}

	del := svc.Handle(&nodev1.ConsoleMessage{
		Body: &nodev1.ConsoleMessage_CredentialDeleteRequest{
			CredentialDeleteRequest: &nodev1.CredentialDeleteRequest{RequestId: "req-2", Alias: "prod-ssh"},
		},
	})
	delResp := del.GetCredentialResponse()
	if delResp == nil || !delResp.GetOk() || delResp.GetAction() != "delete" || delResp.GetRequestId() != "req-2" {
		t.Fatalf("unexpected delete response: %+v", delResp)
	}
	if _, err := store.Get("prod-ssh"); !errors.Is(err, vault.ErrNotFound) {
		t.Fatalf("credential should be deleted, got %v", err)
	}
	// 删除不存在的别名保持幂等成功
	again := svc.Handle(&nodev1.ConsoleMessage{
		Body: &nodev1.ConsoleMessage_CredentialDeleteRequest{
			CredentialDeleteRequest: &nodev1.CredentialDeleteRequest{RequestId: "req-3", Alias: "missing"},
		},
	})
	if !again.GetCredentialResponse().GetOk() {
		t.Fatal("deleting missing credential should be idempotent")
	}
}

func TestHandleRejectsInvalidRequestsWithoutLeakingSecret(t *testing.T) {
	svc, store := newService(t)
	secret := "super-secret-marker"
	cases := []*nodev1.CredentialStoreRequest{
		{RequestId: "r1", Alias: "", Type: "ssh_password", Secret: []byte(secret)},
		{RequestId: "r2", Alias: "a", Type: "", Secret: []byte(secret)},
		{RequestId: "r3", Alias: "a", Type: "ssh_password", Secret: nil},
	}
	for _, req := range cases {
		out := svc.Handle(&nodev1.ConsoleMessage{
			Body: &nodev1.ConsoleMessage_CredentialStoreRequest{CredentialStoreRequest: req},
		})
		resp := out.GetCredentialResponse()
		if resp == nil || resp.GetOk() {
			t.Fatalf("expected failure for %+v", req)
		}
		if resp.GetError() == "" || contains(resp.GetError(), secret) {
			t.Fatalf("error should be non-empty and sanitized: %q", resp.GetError())
		}
	}
	if len(store.List()) != 0 {
		t.Fatalf("invalid requests must not store credentials: %v", store.List())
	}

	del := svc.Handle(&nodev1.ConsoleMessage{
		Body: &nodev1.ConsoleMessage_CredentialDeleteRequest{CredentialDeleteRequest: &nodev1.CredentialDeleteRequest{}},
	})
	if del.GetCredentialResponse().GetOk() {
		t.Fatal("delete without alias should fail")
	}
}

func TestLookupReturnsStoredCredential(t *testing.T) {
	svc, store := newService(t)
	req := &nodev1.CredentialStoreRequest{
		RequestId: "req-1", Alias: "prod-ssh", Type: "ssh_key", Username: "readonly",
		Secret: []byte("key-marker"), Passphrase: "pass", AutoDelete: true,
	}
	svc.Handle(&nodev1.ConsoleMessage{
		Body: &nodev1.ConsoleMessage_CredentialStoreRequest{CredentialStoreRequest: req},
	})
	cred, err := svc.Lookup("prod-ssh")
	if err != nil {
		t.Fatal(err)
	}
	if cred.Type != "ssh_key" || cred.Username != "readonly" || string(cred.Secret) != "key-marker" ||
		cred.Passphrase != "pass" || !cred.AutoDelete {
		t.Fatalf("unexpected credential: %+v", cred)
	}
	if _, err := svc.Lookup("missing"); !errors.Is(err, vault.ErrNotFound) {
		t.Fatalf("expected ErrNotFound, got %v", err)
	}
	_ = store
}

func TestHandleIgnoresNonCredentialMessages(t *testing.T) {
	svc, _ := newService(t)
	if out := svc.Handle(nil); out != nil {
		t.Fatal("nil message should be ignored")
	}
	if out := svc.Handle(&nodev1.ConsoleMessage{
		Body: &nodev1.ConsoleMessage_Ack{Ack: &nodev1.Ack{Seq: 1}},
	}); out != nil {
		t.Fatal("ack should be ignored")
	}
}

func contains(s, sub string) bool {
	if len(sub) == 0 || len(s) < len(sub) {
		return false
	}
	for i := 0; i+len(sub) <= len(s); i++ {
		if s[i:i+len(sub)] == sub {
			return true
		}
	}
	return false
}
