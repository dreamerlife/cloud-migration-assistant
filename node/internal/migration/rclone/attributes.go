package rclone

import (
	"context"
	"fmt"
	"net/url"
	"sort"
	"strings"
	"time"
)

// LocationKind 是迁移端点的存储语义类别（用于判断 ST-06 属性保留与补齐策略）。
type LocationKind string

const (
	LocationLocalFS  LocationKind = "local"
	LocationNFS      LocationKind = "nfs"
	LocationSMB      LocationKind = "smb"
	LocationSFTP     LocationKind = "sftp"
	LocationObjectS3 LocationKind = "object-s3"
)

// IsFileStorage 表示是否为文件存储（本地目录 / NFS / SMB / SFTP）。
func (k LocationKind) IsFileStorage() bool {
	return k == LocationLocalFS || k == LocationNFS || k == LocationSMB || k == LocationSFTP
}

// MtimeTolerance 是比对修改时间时允许的误差（秒级时间戳）。
const MtimeTolerance = time.Second

// FileAttr 描述一个文件系统对象的 ST-06 相关属性。
type FileAttr struct {
	Path       string
	Mode       uint32 // POSIX 权限与特殊位（如 0640、0750）
	UID        int
	GID        int
	ModTime    time.Time
	IsDir      bool
	IsSymlink  bool
	LinkTarget string
}

// DiffFileAttr 返回 actual 与 desired 不一致的属性名（顺序固定：type、link_target、uid、gid、mode、mtime）。
// 硬链接不在此比较：ST-06 要求按独立文件复制，目标端不保留硬链接关系。
func DiffFileAttr(desired, actual FileAttr) []string {
	var diffs []string
	if desired.IsSymlink || actual.IsSymlink {
		if desired.IsSymlink != actual.IsSymlink {
			diffs = append(diffs, "type")
		} else if desired.LinkTarget != actual.LinkTarget {
			diffs = append(diffs, "link_target")
		}
		return diffs
	}
	if desired.IsDir != actual.IsDir {
		diffs = append(diffs, "type")
		return diffs
	}
	if desired.UID != actual.UID || desired.GID != actual.GID {
		diffs = append(diffs, "uid", "gid")
	}
	if desired.Mode&0o7777 != actual.Mode&0o7777 {
		diffs = append(diffs, "mode")
	}
	if !timesEqual(desired.ModTime, actual.ModTime) {
		diffs = append(diffs, "mtime")
	}
	return diffs
}

func timesEqual(a, b time.Time) bool {
	if a.IsZero() || b.IsZero() {
		return a.IsZero() && b.IsZero()
	}
	delta := a.Sub(b)
	if delta < 0 {
		delta = -delta
	}
	return delta <= MtimeTolerance
}

// Command 是补齐步骤要执行的外部命令（参数为独立切片，不经过 shell）。
type Command struct {
	Name   string
	Args   []string
	Reason string
}

// String 返回用于日志展示的命令行。
func (c Command) String() string {
	parts := make([]string, 0, len(c.Args)+1)
	parts = append(parts, c.Name)
	parts = append(parts, c.Args...)
	return strings.Join(parts, " ")
}

// BuildFileFixCommands 根据源属性与目标实测属性生成 chown/chmod/touch 或重建符号链接的命令。
// 仅生成存在差异的命令；无差异时返回空切片。
func BuildFileFixCommands(targetPath string, desired, actual FileAttr) ([]Command, error) {
	if targetPath == "" {
		return nil, fmt.Errorf("rclone: targetPath 不能为空")
	}
	if desired.IsSymlink || actual.IsSymlink {
		if !desired.IsSymlink {
			return nil, fmt.Errorf("rclone: 目标 %s 为符号链接但源不是，需重新传输", targetPath)
		}
		if actual.IsSymlink && actual.LinkTarget == desired.LinkTarget {
			return nil, nil
		}
		cmds := []Command{
			{Name: "rm", Args: []string{"-f", "--", targetPath}, Reason: "移除错误的链接/普通文件"},
			{Name: "ln", Args: []string{"-s", "--", desired.LinkTarget, targetPath}, Reason: "按链接本身重建符号链接"},
		}
		return cmds, nil
	}
	if desired.IsDir != actual.IsDir {
		return nil, fmt.Errorf("rclone: 目标 %s 类型（目录/文件）不一致，需重新传输", targetPath)
	}
	var cmds []Command
	if desired.UID != actual.UID || desired.GID != actual.GID {
		cmds = append(cmds, Command{
			Name:   "chown",
			Args:   []string{fmt.Sprintf("%d:%d", desired.UID, desired.GID), "--", targetPath},
			Reason: "恢复属主与属组",
		})
	}
	if desired.Mode&0o7777 != actual.Mode&0o7777 {
		cmds = append(cmds, Command{
			Name:   "chmod",
			Args:   []string{fmt.Sprintf("%04o", desired.Mode&0o7777), "--", targetPath},
			Reason: "恢复权限位",
		})
	}
	if !timesEqual(desired.ModTime, actual.ModTime) && !desired.ModTime.IsZero() {
		cmds = append(cmds, Command{
			Name:   "touch",
			Args:   []string{"-c", "-d", desired.ModTime.UTC().Format(time.RFC3339Nano), "--", targetPath},
			Reason: "恢复修改时间",
		})
	}
	return cmds, nil
}

// ObjectMetadata 描述对象存储中一个对象的 ST-06 属性。
type ObjectMetadata struct {
	Bucket             string
	Key                string
	ContentType        string
	ContentEncoding    string
	CacheControl       string
	ContentDisposition string
	UserMetadata       map[string]string
	StorageClass       string
}

// S3Request 是一个已构造但未签名的 S3 HTTP 请求（由调用方使用厂商 SDK 或 SigV4 签名）。
type S3Request struct {
	Method  string
	URL     string
	Headers map[string]string
}

// BuildObjectMetadataFixRequest 生成 S3 CopyObject 原位复制请求，使用
// x-amz-metadata-directive: REPLACE 补齐对象元数据（补齐方案的云端元数据修复方式）。
// 调用方负责按目标云（OSS/OBS/COS/ZOS/MinIO）的 SDK 或 SigV4 对请求签名后发送。
func BuildObjectMetadataFixRequest(baseURL string, meta ObjectMetadata) (S3Request, error) {
	if strings.TrimSpace(baseURL) == "" {
		return S3Request{}, fmt.Errorf("rclone: baseURL 不能为空")
	}
	u, err := url.Parse(baseURL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return S3Request{}, fmt.Errorf("rclone: 非法 endpoint %q", baseURL)
	}
	if meta.Bucket == "" || meta.Key == "" {
		return S3Request{}, fmt.Errorf("rclone: bucket 与 key 不能为空")
	}
	if meta.StorageClass != "" && !allowedStorageClasses[meta.StorageClass] {
		return S3Request{}, fmt.Errorf("rclone: 不支持的 S3 存储类 %q", meta.StorageClass)
	}
	for name, v := range map[string]string{
		"Content-Type":        meta.ContentType,
		"Content-Encoding":    meta.ContentEncoding,
		"Cache-Control":       meta.CacheControl,
		"Content-Disposition": meta.ContentDisposition,
	} {
		if err := validateHeaderValue(name, v); err != nil {
			return S3Request{}, err
		}
	}
	escapedBucket := url.PathEscape(meta.Bucket)
	escapedKey := escapeS3Key(meta.Key)

	headers := map[string]string{
		"x-amz-copy-source":        "/" + escapedBucket + "/" + escapedKey,
		"x-amz-metadata-directive": "REPLACE",
	}
	if meta.ContentType != "" {
		headers["Content-Type"] = meta.ContentType
	}
	if meta.ContentEncoding != "" {
		headers["Content-Encoding"] = meta.ContentEncoding
	}
	if meta.CacheControl != "" {
		headers["Cache-Control"] = meta.CacheControl
	}
	if meta.ContentDisposition != "" {
		headers["Content-Disposition"] = meta.ContentDisposition
	}
	if meta.StorageClass != "" {
		headers["x-amz-storage-class"] = meta.StorageClass
	}
	keys := make([]string, 0, len(meta.UserMetadata))
	for k := range meta.UserMetadata {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		name := strings.ToLower(strings.TrimSpace(k))
		name = strings.TrimPrefix(name, "x-amz-meta-")
		if name == "" || strings.ContainsAny(name, " :\r\n\t") {
			return S3Request{}, fmt.Errorf("rclone: 非法用户元数据键 %q", k)
		}
		v := meta.UserMetadata[k]
		if err := validateHeaderValue("x-amz-meta-"+name, v); err != nil {
			return S3Request{}, err
		}
		headers["x-amz-meta-"+name] = v
	}
	return S3Request{
		Method:  "PUT",
		URL:     strings.TrimRight(baseURL, "/") + "/" + escapedBucket + "/" + escapedKey,
		Headers: headers,
	}, nil
}

func escapeS3Key(key string) string {
	parts := strings.Split(key, "/")
	for i, p := range parts {
		parts[i] = url.PathEscape(p)
	}
	return strings.Join(parts, "/")
}

func validateHeaderValue(name, v string) error {
	for i := 0; i < len(v); i++ {
		c := v[i]
		if c == '\r' || c == '\n' || c == 0 || (c < 0x20 && c != '\t') || c == 0x7f {
			return fmt.Errorf("rclone: 头部 %s 含非法控制字符", name)
		}
	}
	return nil
}

// RequestDoer 执行已构造的 S3 请求（由调用方实现签名与发送）。
type RequestDoer interface {
	DoS3Request(ctx context.Context, baseURL string, req S3Request) error
}

// AttributeSyncer 是 rclone 之后属性同步补齐步骤的入口（T7-10 使用）。
type AttributeSyncer struct {
	Cmd      CommandRunner
	Requests RequestDoer
}

// FixFile 生成并执行（若注入 Cmd）文件属性补齐命令。
func (s *AttributeSyncer) FixFile(ctx context.Context, targetPath string, desired, actual FileAttr) ([]Command, error) {
	cmds, err := BuildFileFixCommands(targetPath, desired, actual)
	if err != nil {
		return nil, err
	}
	if s == nil || s.Cmd == nil {
		return cmds, nil
	}
	for _, c := range cmds {
		if _, _, err := s.Cmd.Run(ctx, c.Name, c.Args...); err != nil {
			return cmds, fmt.Errorf("rclone: 属性同步命令 %s 执行失败: %w", c.Name, err)
		}
	}
	return cmds, nil
}

// FixObjectMetadata 生成并执行（若注入 Requests）对象元数据补齐请求。
func (s *AttributeSyncer) FixObjectMetadata(ctx context.Context, baseURL string, meta ObjectMetadata) (S3Request, error) {
	req, err := BuildObjectMetadataFixRequest(baseURL, meta)
	if err != nil {
		return S3Request{}, err
	}
	if s == nil || s.Requests == nil {
		return req, nil
	}
	if err := s.Requests.DoS3Request(ctx, baseURL, req); err != nil {
		return req, fmt.Errorf("rclone: 对象元数据补齐请求失败: %w", err)
	}
	return req, nil
}
