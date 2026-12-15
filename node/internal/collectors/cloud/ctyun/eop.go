package ctyun

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"cma/node/internal/collectors/cloud"
)

var cstZone = time.FixedZone("CST", 8*3600)

// eopClient 按天翼云官方 EOP（OpenAPI）签名规范实现的轻量 HTTP 客户端，
// 用于官方 Go SDK 未覆盖的 ELB / EIP / 云监控 / ZOS OpenAPI。
type eopClient struct {
	accessKey string
	secretKey string
	http      *http.Client
	now       func() time.Time
	reqID     func() string
	secrets   []string
}

func newEOPClient(accessKey, secretKey string, hc *http.Client) *eopClient {
	if hc == nil {
		hc = &http.Client{Timeout: 30 * time.Second}
	}
	return &eopClient{
		accessKey: accessKey,
		secretKey: secretKey,
		http:      hc,
		now:       time.Now,
		reqID:     newRequestID,
		secrets:   []string{accessKey, secretKey},
	}
}

func newRequestID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return fmt.Sprintf("%032x", time.Now().UnixNano())
	}
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}

// eopSign 计算 Eop-Authorization 头（算法与官方 ctyun-sdk-go GetSign 一致）。
func eopSign(query string, body []byte, eopDate string, requestID, ak, sk string) string {
	bodySum := sha256.Sum256(body)
	bodyHash := hex.EncodeToString(bodySum[:])
	sigString := fmt.Sprintf("ctyun-eop-request-id:%s\neop-date:%s\n\n%s\n%s",
		requestID, eopDate, query, bodyHash)
	datePart := eopDate[:8]
	ktime := hmacSHA256(sk, eopDate)
	kAk := hmacSHA256(string(ktime), ak)
	kdate := hmacSHA256(string(kAk), datePart)
	sig := hmacSHA256(string(kdate), sigString)
	return ak + " Headers=ctyun-eop-request-id;eop-date Signature=" + base64.StdEncoding.EncodeToString(sig)
}

func hmacSHA256(key, data string) []byte {
	m := hmac.New(sha256.New, []byte(key))
	m.Write([]byte(data))
	return m.Sum(nil)
}

type eopEnvelope struct {
	StatusCode  flexString      `json:"statusCode"`
	ErrorCode   flexString      `json:"errorCode"`
	Message     string          `json:"message"`
	Description string          `json:"description"`
	RequestID   string          `json:"requestID"`
	ReturnObj   json.RawMessage `json:"returnObj"`
}

func (c *eopClient) do(ctx context.Context, api, method, endpoint, path string, query url.Values, body any, out any) error {
	var bodyBytes []byte
	if body != nil {
		var err error
		bodyBytes, err = json.Marshal(body)
		if err != nil {
			return &cloud.APIError{Provider: cloud.ProviderCtyun, API: api, Kind: cloud.KindBadRequest, Message: cloud.Redact(err.Error(), c.secrets...)}
		}
	}
	var rawQuery string
	if query != nil {
		rawQuery = query.Encode()
	}
	eopDate := c.now().In(cstZone).Format("20060102T150405Z")
	reqID := c.reqID()
	authHeader := eopSign(rawQuery, bodyBytes, eopDate, reqID, c.accessKey, c.secretKey)

	base := endpoint
	if !strings.Contains(base, "://") {
		base = "https://" + base
	}
	fullURL := strings.TrimRight(base, "/") + path
	if rawQuery != "" {
		fullURL += "?" + rawQuery
	}
	var reader io.Reader
	if bodyBytes != nil {
		reader = bytes.NewReader(bodyBytes)
	}
	req, err := http.NewRequestWithContext(ctx, method, fullURL, reader)
	if err != nil {
		return &cloud.APIError{Provider: cloud.ProviderCtyun, API: api, Kind: cloud.KindBadRequest, Message: cloud.Redact(err.Error(), c.secrets...)}
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "cma-node/1.0 (cloud-collector)")
	req.Header.Set("ctyun-eop-request-id", reqID)
	req.Header.Set("Eop-date", eopDate)
	req.Header.Set("Eop-Authorization", authHeader)

	resp, err := c.http.Do(req)
	if err != nil {
		return cloud.NewNetworkError(cloud.ProviderCtyun, api, err, c.secrets...)
	}
	defer func() { _ = resp.Body.Close() }()
	raw, readErr := io.ReadAll(resp.Body)
	if readErr != nil {
		return cloud.NewAPIError(cloud.ProviderCtyun, api, resp.StatusCode, "ReadBodyError", readErr.Error(), reqID, c.secrets...)
	}
	var env eopEnvelope
	if err := json.Unmarshal(raw, &env); err != nil {
		msg := string(raw)
		if len(msg) > 512 {
			msg = msg[:512]
		}
		return cloud.NewAPIError(cloud.ProviderCtyun, api, resp.StatusCode, "InvalidResponse", msg, reqID, c.secrets...)
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 || env.StatusCode.String() != "800" {
		code := env.ErrorCode.String()
		if code == "" {
			code = env.StatusCode.String()
		}
		msg := env.Description
		if msg == "" {
			msg = env.Message
		}
		reqIDOut := env.RequestID
		if reqIDOut == "" {
			reqIDOut = reqID
		}
		return cloud.NewAPIError(cloud.ProviderCtyun, api, resp.StatusCode, code, msg, reqIDOut, c.secrets...)
	}
	if out != nil && len(env.ReturnObj) > 0 && string(env.ReturnObj) != "null" {
		if err := json.Unmarshal(env.ReturnObj, out); err != nil {
			return cloud.NewAPIError(cloud.ProviderCtyun, api, resp.StatusCode, "DecodeReturnObjError", err.Error(), reqID, c.secrets...)
		}
	}
	return nil
}

// flexString 兼容云 API 中字符串/数字混用的字段。
type flexString string

func (f *flexString) UnmarshalJSON(b []byte) error {
	s := strings.TrimSpace(string(b))
	if s == "null" {
		*f = ""
		return nil
	}
	if len(s) >= 2 && s[0] == '"' {
		var v string
		if err := json.Unmarshal(b, &v); err != nil {
			return err
		}
		*f = flexString(v)
		return nil
	}
	*f = flexString(s)
	return nil
}

func (f flexString) String() string { return string(f) }

// flexFloat 兼容数字与字符串形式的数值。
type flexFloat float64

func (f *flexFloat) UnmarshalJSON(b []byte) error {
	s := strings.Trim(strings.TrimSpace(string(b)), `"`)
	if s == "" || s == "null" || s == "NaN" || s == "nan" {
		*f = 0
		return nil
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil {
		return err
	}
	*f = flexFloat(v)
	return nil
}

func (f flexFloat) Float64() float64 { return float64(f) }
