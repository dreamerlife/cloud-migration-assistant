package certkit

import (
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"fmt"
	"os"
)

// ParseCertificate 解析 PEM 中的第一张证书。
func ParseCertificate(certPEM []byte) (*x509.Certificate, error) {
	certs, err := ParseCertificates(certPEM)
	if err != nil {
		return nil, err
	}
	return certs[0], nil
}

// ParseCertificates 解析 PEM 中的全部证书（CA 证书链可能包含多张）。
func ParseCertificates(certPEM []byte) ([]*x509.Certificate, error) {
	var certs []*x509.Certificate
	rest := certPEM
	for {
		var block *pem.Block
		block, rest = pem.Decode(rest)
		if block == nil {
			break
		}
		if block.Type != "CERTIFICATE" {
			continue
		}
		cert, err := x509.ParseCertificate(block.Bytes)
		if err != nil {
			return nil, fmt.Errorf("parse certificate: %w", err)
		}
		certs = append(certs, cert)
	}
	if len(certs) == 0 {
		return nil, errors.New("no certificate found in pem data")
	}
	return certs, nil
}

// MergeCaPem 合并现有与新的 CA 证书链并按 DER 去重，返回合并结果与是否有新增证书。
// CA 轮换期间同时信任新旧两条链，避免节点因服务端证书尚未换签而握手失败。
func MergeCaPem(existing, incoming []byte) (merged []byte, added bool, err error) {
	seen := make(map[string]bool)
	var blocks []*pem.Block
	appendAll := func(data []byte) {
		rest := data
		for {
			var block *pem.Block
			block, rest = pem.Decode(rest)
			if block == nil {
				return
			}
			if block.Type != "CERTIFICATE" {
				continue
			}
			key := string(block.Bytes)
			if seen[key] {
				continue
			}
			seen[key] = true
			blocks = append(blocks, block)
		}
	}
	appendAll(existing)
	before := len(blocks)
	appendAll(incoming)
	if len(blocks) == 0 {
		return nil, false, errors.New("no certificate found in pem data")
	}
	for _, block := range blocks {
		merged = append(merged, pem.EncodeToMemory(block)...)
	}
	return merged, len(blocks) > before, nil
}

// WriteKeyPair 替换证书与私钥：先校验两者配对，证书写入失败时回滚私钥，
// 避免留下「新私钥 + 旧证书」的不可用组合。
func WriteKeyPair(certPath, keyPath string, certPEM, keyPEM []byte) error {
	if certPath == "" || keyPath == "" {
		return errors.New("certificate and key paths are required")
	}
	if _, err := tls.X509KeyPair(certPEM, keyPEM); err != nil {
		return fmt.Errorf("certificate and key do not match: %w", err)
	}
	oldKey, keyErr := os.ReadFile(keyPath)
	if err := WriteFileAtomic(keyPath, keyPEM, 0o600); err != nil {
		return err
	}
	if err := WriteFileAtomic(certPath, certPEM, 0o600); err != nil {
		if keyErr == nil {
			// 证书写入失败时恢复旧私钥，保持磁盘上仍是一对可用的证书与私钥。
			_ = WriteFileAtomic(keyPath, oldKey, 0o600)
		}
		return err
	}
	return nil
}
