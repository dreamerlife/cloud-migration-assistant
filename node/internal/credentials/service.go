// Package credentials 处理控制台经 mTLS 流下发的凭据保存/删除请求（T2-01）。
// 凭据明文只在内存中流转，落盘前由 vault 用 AES-256-GCM 加密；失败原因不包含任何敏感值。
package credentials

import (
	"encoding/json"
	"errors"
	"fmt"
	"sync"

	nodev1 "cma/node/internal/pb/nodev1"
	"cma/node/internal/vault"
)

type Service struct {
	mu    sync.Mutex // 将版本检查与删除作为一次操作，避免同名写入穿插。
	store *vault.Store
}

func NewService(store *vault.Store) *Service {
	return &Service{store: store}
}

type payload struct {
	Alias      string `json:"alias"`
	Type       string `json:"type"`
	Username   string `json:"username"`
	Secret     []byte `json:"secret"`
	Passphrase string `json:"passphrase,omitempty"`
	AutoDelete bool   `json:"autoDelete"`
	Version    string `json:"version,omitempty"`
}

// StoredCredential 节点 vault 中解密后的凭据（仅节点内存使用，不写日志、不回传控制台）。
type StoredCredential struct {
	Alias      string
	Type       string
	Username   string
	Secret     []byte
	Passphrase string
	AutoDelete bool
	Version    string
}

// Lookup 读取指定别名的凭据明文（供 SSH/WinRM 采集器建立连接，T2-03/T2-05）。
func (s *Service) Lookup(alias string) (StoredCredential, error) {
	if s == nil || s.store == nil {
		return StoredCredential{}, errors.New("credentials: service not configured")
	}
	raw, err := s.store.Get(alias)
	if err != nil {
		return StoredCredential{}, err
	}
	var p payload
	if err := json.Unmarshal(raw, &p); err != nil {
		return StoredCredential{}, fmt.Errorf("credentials: decode stored credential: %w", err)
	}
	return StoredCredential(p), nil
}

// Handle 处理一条控制台消息；是凭据请求时返回待发送的 CredentialResponse，否则返回 nil。
func (s *Service) Handle(msg *nodev1.ConsoleMessage) *nodev1.NodeMessage {
	if msg == nil || s == nil || s.store == nil {
		return nil
	}
	switch body := msg.GetBody().(type) {
	case *nodev1.ConsoleMessage_CredentialStoreRequest:
		return responseMessage(s.storeCredential(body.CredentialStoreRequest))
	case *nodev1.ConsoleMessage_CredentialDeleteRequest:
		return responseMessage(s.deleteCredential(body.CredentialDeleteRequest))
	default:
		return nil
	}
}

func (s *Service) storeCredential(req *nodev1.CredentialStoreRequest) *nodev1.CredentialResponse {
	if req == nil {
		return failure("", "", "store", "invalid credential request")
	}
	if req.GetAlias() == "" || req.GetType() == "" || len(req.GetSecret()) == 0 {
		return failure(req.GetRequestId(), req.GetAlias(), "store", "alias, type and secret are required")
	}
	data, err := json.Marshal(payload{
		Alias:      req.GetAlias(),
		Type:       req.GetType(),
		Username:   req.GetUsername(),
		Secret:     req.GetSecret(),
		Passphrase: req.GetPassphrase(),
		AutoDelete: req.GetAutoDelete(),
		Version:    req.GetCredentialVersion(),
	})
	if err != nil {
		return failure(req.GetRequestId(), req.GetAlias(), "store", "encode credential failed")
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := s.store.Put(req.GetAlias(), data); err != nil {
		return failure(req.GetRequestId(), req.GetAlias(), "store", "vault write failed")
	}
	return &nodev1.CredentialResponse{
		RequestId:     req.GetRequestId(),
		Alias:         req.GetAlias(),
		Action:        "store",
		Ok:            true,
		StoredVersion: req.GetCredentialVersion(),
	}
}

func (s *Service) deleteCredential(req *nodev1.CredentialDeleteRequest) *nodev1.CredentialResponse {
	if req == nil || req.GetAlias() == "" {
		requestID, alias := "", ""
		if req != nil {
			requestID, alias = req.GetRequestId(), req.GetAlias()
		}
		return failure(requestID, alias, "delete", "alias is required")
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	current, err := s.Lookup(req.GetAlias())
	if err != nil && !errors.Is(err, vault.ErrNotFound) {
		return failure(req.GetRequestId(), req.GetAlias(), "delete", "vault read failed")
	}
	if err == nil && current.Version != req.GetExpectedVersion() {
		return failure(req.GetRequestId(), req.GetAlias(), "delete", "credential version changed")
	}
	if err := s.store.Delete(req.GetAlias()); err != nil && !errors.Is(err, vault.ErrNotFound) {
		return failure(req.GetRequestId(), req.GetAlias(), "delete", "vault delete failed")
	}
	return &nodev1.CredentialResponse{
		RequestId: req.GetRequestId(),
		Alias:     req.GetAlias(),
		Action:    "delete",
		Ok:        true,
	}
}

func failure(requestID, alias, action, reason string) *nodev1.CredentialResponse {
	return &nodev1.CredentialResponse{
		RequestId: requestID,
		Alias:     alias,
		Action:    action,
		Ok:        false,
		Error:     fmt.Sprintf("credentials: %s", reason),
	}
}

func responseMessage(resp *nodev1.CredentialResponse) *nodev1.NodeMessage {
	if resp == nil {
		return nil
	}
	return &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_CredentialResponse{CredentialResponse: resp},
	}
}
