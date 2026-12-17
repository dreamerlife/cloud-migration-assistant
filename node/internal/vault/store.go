package vault

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"sync"
)

const (
	masterKeyFile = "master.key"
	entriesFile   = "credentials.json"
	storeVersion  = 1
)

// ErrNotFound 表示凭据不存在。
var ErrNotFound = errors.New("vault: credential not found")

type storeDocument struct {
	Version int               `json:"version"`
	Entries map[string]string `json:"entries"`
}

// Store 是持久化的凭据保险箱：主密钥与密文均落盘在节点 data_dir/vault 下（权限 0600），
// 磁盘上只保存 AES-256-GCM 密文；凭据从不上报控制台（架构 4.3、T2-01）。
type Store struct {
	mu      sync.Mutex
	vault   *Vault
	path    string
	entries map[string][]byte
}

// OpenStore 打开（或初始化）目录下的凭据保险箱：master.key（0600）与 credentials.json（0600）。
func OpenStore(dir string) (*Store, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	if err := os.Chmod(dir, 0o700); err != nil {
		return nil, err
	}
	v, err := Open(filepath.Join(dir, masterKeyFile))
	if err != nil {
		return nil, err
	}
	s := &Store{
		vault:   v,
		path:    filepath.Join(dir, entriesFile),
		entries: map[string][]byte{},
	}
	data, err := os.ReadFile(s.path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	var doc storeDocument
	if err := json.Unmarshal(data, &doc); err != nil {
		return nil, fmt.Errorf("vault: parse credential store: %w", err)
	}
	for alias, encoded := range doc.Entries {
		sealed, err := base64.StdEncoding.DecodeString(encoded)
		if err != nil {
			return nil, fmt.Errorf("vault: decode credential %q: %w", alias, err)
		}
		s.entries[alias] = sealed
	}
	return s, nil
}

// Put 加密并保存（或覆盖）指定别名的凭据明文。
func (s *Store) Put(alias string, payload []byte) error {
	if alias == "" {
		return errors.New("vault: alias is required")
	}
	if payload == nil {
		return errors.New("vault: credential payload is required")
	}
	sealed, err := s.vault.Seal(payload)
	if err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	next := make(map[string][]byte, len(s.entries)+1)
	for k, v := range s.entries {
		next[k] = v
	}
	next[alias] = sealed
	if err := s.persistLocked(next); err != nil {
		return err
	}
	s.entries = next
	return nil
}

// Get 读取并解密指定别名的凭据明文。
func (s *Store) Get(alias string) ([]byte, error) {
	s.mu.Lock()
	sealed, ok := s.entries[alias]
	s.mu.Unlock()
	if !ok {
		return nil, ErrNotFound
	}
	plain, err := s.vault.Open(sealed)
	if err != nil {
		return nil, fmt.Errorf("vault: open credential %q: %w", alias, err)
	}
	return plain, nil
}

// Delete 删除指定别名的凭据；不存在时返回 ErrNotFound。
func (s *Store) Delete(alias string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.entries[alias]; !ok {
		return ErrNotFound
	}
	next := make(map[string][]byte, len(s.entries)-1)
	for k, v := range s.entries {
		if k != alias {
			next[k] = v
		}
	}
	if err := s.persistLocked(next); err != nil {
		return err
	}
	s.entries = next
	return nil
}

// Has 返回指定别名是否存在。
func (s *Store) Has(alias string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, ok := s.entries[alias]
	return ok
}

// List 返回全部凭据别名（已排序），不包含明文。
func (s *Store) List() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	aliases := make([]string, 0, len(s.entries))
	for alias := range s.entries {
		aliases = append(aliases, alias)
	}
	sort.Strings(aliases)
	return aliases
}

// persistLocked 原子写入密文文件（临时文件 0600 + rename），调用方需持有 s.mu。
func (s *Store) persistLocked(entries map[string][]byte) error {
	doc := storeDocument{Version: storeVersion, Entries: make(map[string]string, len(entries))}
	for alias, sealed := range entries {
		doc.Entries[alias] = base64.StdEncoding.EncodeToString(sealed)
	}
	data, err := json.Marshal(doc)
	if err != nil {
		return err
	}
	dir := filepath.Dir(s.path)
	tmp, err := os.CreateTemp(dir, "credentials-*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer func() { _ = os.Remove(tmpName) }()
	if err := tmp.Chmod(0o600); err != nil {
		_ = tmp.Close()
		return err
	}
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, s.path)
}
