package session

import (
	"crypto/ecdsa"
	"crypto/x509"
	"errors"
	"fmt"
	"os"
	"time"

	nodev1 "cma/node/internal/pb/nodev1"

	"cma/node/internal/certkit"
)

// RenewBefore 证书续签窗口：到期前 30 天内发起续签（架构 7.3，与控制台 NodeOnlinePolicy.RENEW_BEFORE 一致）。
const RenewBefore = 30 * 24 * time.Hour

// certificateExpiry 读取当前客户端证书的到期时间。
func certificateExpiry(certFile string) (time.Time, error) {
	certPEM, err := os.ReadFile(certFile)
	if err != nil {
		return time.Time{}, fmt.Errorf("read certificate: %w", err)
	}
	return certkit.CertificateNotAfter(certPEM)
}

// shouldRenew 判断证书是否进入续签窗口。
func shouldRenew(expiresAt, now time.Time) bool {
	return !now.Before(expiresAt.Add(-RenewBefore))
}

// newRenewRequest 在本地生成新密钥对与 CSR。控制台按 CSR 中的公钥签发，
// 新证书与新私钥配对；旧私钥在收到响应并写盘成功后才被替换。
func newRenewRequest(nodeID string) (*ecdsa.PrivateKey, *nodev1.NodeMessage, error) {
	key, err := certkit.GenerateKey()
	if err != nil {
		return nil, nil, err
	}
	csr, err := certkit.CreateCSR(key, nodeID)
	if err != nil {
		return nil, nil, err
	}
	return key, &nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_CertRenewRequest{
			CertRenewRequest: &nodev1.CertRenewRequest{CsrPem: csr},
		},
	}, nil
}

// applyRenewal 校验续签响应并把新证书、私钥与 CA 写盘。
//
// 校验顺序：响应非空 → 新证书与新私钥配对 → 新证书由响应中的 CA 签发 → 写盘。
// 任一步失败都不改动磁盘上的现有证书，节点继续用旧证书保持连接。
func applyRenewal(cfg renewTarget, key *ecdsa.PrivateKey, resp *nodev1.CertRenewResponse) error {
	if resp.GetCertificatePem() == "" {
		return errors.New("renew response contains no certificate")
	}
	certPEM := []byte(resp.GetCertificatePem())
	keyPEM, err := certkit.EncodeKey(key)
	if err != nil {
		return err
	}
	cert, err := certkit.ParseCertificate(certPEM)
	if err != nil {
		return err
	}
	if caPEM := resp.GetCaCertificatePem(); caPEM != "" {
		if err := verifyIssuedBy(cert, []byte(caPEM)); err != nil {
			return err
		}
	}
	if err := certkit.WriteKeyPair(cfg.certFile, cfg.keyFile, certPEM, keyPEM); err != nil {
		return err
	}
	if caPEM := resp.GetCaCertificatePem(); caPEM != "" && cfg.caFile != "" {
		existing, _ := os.ReadFile(cfg.caFile)
		merged, added, err := certkit.MergeCaPem(existing, []byte(caPEM))
		if err == nil && added {
			// CA 轮换：合并新旧两条链，节点同时信任两者，避免服务端证书尚未换签时握手失败。
			if err := certkit.WriteFileAtomic(cfg.caFile, merged, 0o600); err != nil {
				return fmt.Errorf("write merged ca: %w", err)
			}
		}
	}
	return nil
}

// verifyIssuedBy 确认证书由给定 CA 链中的某一张签发。
func verifyIssuedBy(cert *x509.Certificate, caPEM []byte) error {
	cas, err := certkit.ParseCertificates(caPEM)
	if err != nil {
		return fmt.Errorf("parse ca certificate chain: %w", err)
	}
	for _, ca := range cas {
		if err := cert.CheckSignatureFrom(ca); err == nil {
			return nil
		}
	}
	return errors.New("renewed certificate is not signed by the returned ca")
}

// renewTarget 续签写盘目标。
type renewTarget struct {
	certFile string
	keyFile  string
	caFile   string
}
