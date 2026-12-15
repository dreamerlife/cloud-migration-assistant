package rclone

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// RemoteType 是 rclone remote 类型。NFS 在 rclone 中没有独立后端：
// 由操作系统挂载为本地目录后通过 local 后端访问（MountArgs 生成挂载命令）。
type RemoteType string

const (
	RemoteLocal RemoteType = "local"
	RemoteS3    RemoteType = "s3"
	RemoteSFTP  RemoteType = "sftp"
	RemoteSMB   RemoteType = "smb"
	RemoteNFS   RemoteType = "nfs"
)

// S3Provider 对应 rclone s3 后端的 provider 取值。
type S3Provider string

const (
	S3MinIO           S3Provider = "Minio"
	S3AliyunOSS       S3Provider = "Alibaba"
	S3HuaweiOBS       S3Provider = "HuaweiOBS"
	S3TencentCOS      S3Provider = "TencentCOS"
	S3ChinaTelecomZOS S3Provider = "Other"
	S3AWS             S3Provider = "AWS"
	S3Other           S3Provider = "Other"
)

// S3ProviderForCloud 将产品内的目标云标识映射为 rclone provider。
// 阿里云 OSS、华为云 OBS、腾讯云 COS 有专门后端；天翼云 ZOS 使用通用 S3 兼容模式。
func S3ProviderForCloud(cloud string) (S3Provider, error) {
	switch strings.ToLower(strings.TrimSpace(cloud)) {
	case "minio":
		return S3MinIO, nil
	case "oss", "aliyun", "alibaba":
		return S3AliyunOSS, nil
	case "obs", "huawei":
		return S3HuaweiOBS, nil
	case "cos", "tencent":
		return S3TencentCOS, nil
	case "zos", "ctyun", "chinatelecom":
		return S3ChinaTelecomZOS, nil
	case "aws":
		return S3AWS, nil
	case "s3", "other":
		return S3Other, nil
	default:
		return "", fmt.Errorf("rclone: 未知云厂商 %q", cloud)
	}
}

// NFSMount 描述 NFS 挂载参数（rclone 通过挂载后的本地目录访问 NFS）。
type NFSMount struct {
	Server     string
	Export     string
	MountPoint string
	Version    string // 3、4、4.1、4.2
	ReadOnly   bool
	Options    []string
}

// Validate 校验 NFS 挂载参数。
func (m NFSMount) Validate() error {
	if m.Server == "" || m.MountPoint == "" {
		return fmt.Errorf("rclone: NFS 挂载需要 Server 与 MountPoint")
	}
	if !strings.HasPrefix(m.MountPoint, "/") {
		return fmt.Errorf("rclone: NFS MountPoint 必须为绝对路径: %q", m.MountPoint)
	}
	switch m.Version {
	case "3", "4", "4.1", "4.2":
	default:
		return fmt.Errorf("rclone: 不支持的 NFS 版本 %q（支持 3/4/4.1/4.2）", m.Version)
	}
	if m.Export == "" {
		return fmt.Errorf("rclone: NFS Export 不能为空")
	}
	return nil
}

// MountArgs 返回 mount -t nfs 命令参数（不含可执行文件名）。
func (m NFSMount) MountArgs() ([]string, error) {
	if err := m.Validate(); err != nil {
		return nil, err
	}
	opts := []string{"vers=" + m.Version}
	if m.ReadOnly {
		opts = append(opts, "ro")
	} else {
		opts = append(opts, "rw")
	}
	opts = append(opts, m.Options...)
	return []string{"-t", "nfs", "-o", strings.Join(opts, ","), m.Server + ":" + m.Export, m.MountPoint}, nil
}

// RemoteConfig 生成 rclone 配置文件中的一段 [name]。
type RemoteConfig struct {
	Name string
	Type RemoteType

	// S3
	Provider        S3Provider
	Endpoint        string
	Region          string
	AccessKeyID     string
	SecretAccessKey string
	StorageClass    string
	ForcePathStyle  bool
	NoCheckBucket   bool

	// SFTP / SMB
	Host     string
	Port     int
	User     string
	Password string
	KeyFile  string
	Domain   string

	// local / NFS（NFS 需要设置 NFS，并先按 NFS.MountArgs 挂载）
	NFS *NFSMount
}

// Validate 校验 remote 配置。
func (r *RemoteConfig) Validate() error {
	if r == nil {
		return fmt.Errorf("rclone: remote 配置为空")
	}
	if !validRemoteName(r.Name) {
		return fmt.Errorf("rclone: 非法 remote 名称 %q", r.Name)
	}
	switch r.Type {
	case RemoteLocal:
		return nil
	case RemoteNFS:
		if r.NFS == nil {
			return fmt.Errorf("rclone: NFS remote 需要 NFS 挂载配置")
		}
		return r.NFS.Validate()
	case RemoteS3:
		if r.Provider == "" {
			return fmt.Errorf("rclone: S3 remote 需要 Provider")
		}
		if (r.Provider == S3MinIO || r.Provider == S3Other || r.Provider == S3ChinaTelecomZOS) && r.Endpoint == "" {
			return fmt.Errorf("rclone: S3 兼容 remote 需要 Endpoint")
		}
		if r.Provider != S3AWS && (r.AccessKeyID == "" || r.SecretAccessKey == "") {
			return fmt.Errorf("rclone: S3 remote 需要 AccessKeyID 与 SecretAccessKey")
		}
		if r.StorageClass != "" && !allowedStorageClasses[r.StorageClass] {
			return fmt.Errorf("rclone: 不支持的 S3 存储类 %q", r.StorageClass)
		}
		return nil
	case RemoteSFTP:
		if r.Host == "" {
			return fmt.Errorf("rclone: SFTP remote 需要 Host")
		}
		if r.Password == "" && r.KeyFile == "" {
			return fmt.Errorf("rclone: SFTP remote 需要 Password 或 KeyFile")
		}
		if r.Port < 0 || r.Port > 65535 {
			return fmt.Errorf("rclone: SFTP 端口无效 %d", r.Port)
		}
		return nil
	case RemoteSMB:
		if r.Host == "" {
			return fmt.Errorf("rclone: SMB remote 需要 Host")
		}
		if r.Port < 0 || r.Port > 65535 {
			return fmt.Errorf("rclone: SMB 端口无效 %d", r.Port)
		}
		return nil
	default:
		return fmt.Errorf("rclone: 不支持的 remote 类型 %q", r.Type)
	}
}

func validRemoteName(name string) bool {
	if name == "" {
		return false
	}
	for _, c := range name {
		valid := c >= 'a' && c <= 'z'
		valid = valid || (c >= 'A' && c <= 'Z')
		valid = valid || (c >= '0' && c <= '9')
		valid = valid || c == '_' || c == '-' || c == '.'
		if !valid {
			return false
		}
	}
	return true
}

// Section 渲染 remote 的 INI 配置段。
func (r *RemoteConfig) Section() (string, error) {
	if err := r.Validate(); err != nil {
		return "", err
	}
	var b strings.Builder
	fmt.Fprintf(&b, "[%s]\n", r.Name)
	typ := string(r.Type)
	if r.Type == RemoteNFS {
		// rclone 无 NFS 后端：挂载后按 local 访问。
		typ = string(RemoteLocal)
	}
	fmt.Fprintf(&b, "type = %s\n", typ)
	switch r.Type {
	case RemoteS3:
		fmt.Fprintf(&b, "provider = %s\n", r.Provider)
		if r.Endpoint != "" {
			fmt.Fprintf(&b, "endpoint = %s\n", r.Endpoint)
		}
		if r.Region != "" {
			fmt.Fprintf(&b, "region = %s\n", r.Region)
		}
		if r.AccessKeyID != "" {
			fmt.Fprintf(&b, "access_key_id = %s\n", r.AccessKeyID)
		}
		if r.SecretAccessKey != "" {
			fmt.Fprintf(&b, "secret_access_key = %s\n", r.SecretAccessKey)
		}
		if r.StorageClass != "" {
			fmt.Fprintf(&b, "storage_class = %s\n", r.StorageClass)
		}
		if r.ForcePathStyle {
			b.WriteString("force_path_style = true\n")
		}
		if r.NoCheckBucket {
			b.WriteString("no_check_bucket = true\n")
		}
	case RemoteSFTP:
		fmt.Fprintf(&b, "host = %s\n", r.Host)
		if r.Port > 0 {
			fmt.Fprintf(&b, "port = %d\n", r.Port)
		}
		if r.User != "" {
			fmt.Fprintf(&b, "user = %s\n", r.User)
		}
		if r.Password != "" {
			pass, err := Obscure(r.Password)
			if err != nil {
				return "", err
			}
			fmt.Fprintf(&b, "pass = %s\n", pass)
		}
		if r.KeyFile != "" {
			fmt.Fprintf(&b, "key_file = %s\n", r.KeyFile)
		}
	case RemoteSMB:
		fmt.Fprintf(&b, "host = %s\n", r.Host)
		if r.Port > 0 {
			fmt.Fprintf(&b, "port = %d\n", r.Port)
		}
		if r.User != "" {
			fmt.Fprintf(&b, "user = %s\n", r.User)
		}
		if r.Password != "" {
			pass, err := Obscure(r.Password)
			if err != nil {
				return "", err
			}
			fmt.Fprintf(&b, "pass = %s\n", pass)
		}
		if r.Domain != "" {
			fmt.Fprintf(&b, "domain = %s\n", r.Domain)
		}
	case RemoteLocal, RemoteNFS:
		// root/挂载点在路径中指定，如 remote:/mnt/nfs/dir
	}
	return b.String(), nil
}

// Path 返回 remote:path 形式的 rclone 路径。
func (r *RemoteConfig) Path(sub string) string {
	return r.Name + ":" + sub
}

// WriteConfig 将多个 remote 配置写入 w。
func WriteConfig(w io.Writer, remotes ...*RemoteConfig) error {
	if _, err := io.WriteString(w, "# Generated by cma node migration/rclone; do not edit manually.\n"); err != nil {
		return err
	}
	for i, r := range remotes {
		section, err := r.Section()
		if err != nil {
			return err
		}
		if i > 0 {
			if _, err := io.WriteString(w, "\n"); err != nil {
				return err
			}
		}
		if _, err := io.WriteString(w, section); err != nil {
			return err
		}
	}
	return nil
}

// WriteConfigFile 在 dir 下创建权限为 0600 的临时配置文件并写入 remote 配置。
func WriteConfigFile(dir string, remotes ...*RemoteConfig) (string, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return "", err
	}
	f, err := os.CreateTemp(dir, "rclone-*.conf")
	if err != nil {
		return "", err
	}
	name := f.Name()
	if err := f.Chmod(0o600); err != nil {
		_ = f.Close()
		_ = os.Remove(name)
		return "", err
	}
	if err := WriteConfig(f, remotes...); err != nil {
		_ = f.Close()
		_ = os.Remove(name)
		return "", err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(name)
		return "", err
	}
	return filepath.Clean(name), nil
}

// rclone obscure 静态密钥（与 rclone fs/config/obscure 一致）。
var cryptKey = []byte{
	0x9c, 0x93, 0x5b, 0x48, 0x73, 0x0a, 0x55, 0x4d,
	0x6b, 0xfd, 0x7c, 0x63, 0xc8, 0x86, 0xa9, 0x2b,
	0xd3, 0x90, 0x19, 0x8e, 0xb8, 0x12, 0x8a, 0xfb,
	0xf4, 0xde, 0x16, 0x2b, 0x8b, 0x95, 0xf6, 0x38,
}

// Obscure 按 rclone 算法混淆口令（AES-256-CTR + 随机 IV，base64 raw URL）。
func Obscure(plain string) (string, error) {
	iv := make([]byte, aes.BlockSize)
	if _, err := rand.Read(iv); err != nil {
		return "", err
	}
	block, err := aes.NewCipher(cryptKey)
	if err != nil {
		return "", err
	}
	out := make([]byte, len(plain))
	cipher.NewCTR(block, iv).XORKeyStream(out, []byte(plain))
	return base64.RawURLEncoding.EncodeToString(append(iv, out...)), nil
}

// Reveal 还原 rclone obscure 后的口令。
func Reveal(obscured string) (string, error) {
	data, err := base64.RawURLEncoding.DecodeString(obscured)
	if err != nil {
		return "", fmt.Errorf("rclone: 无效的 obscurred 值: %w", err)
	}
	if len(data) <= aes.BlockSize {
		return "", fmt.Errorf("rclone: obscurred 值长度不足")
	}
	iv, ct := data[:aes.BlockSize], data[aes.BlockSize:]
	block, err := aes.NewCipher(cryptKey)
	if err != nil {
		return "", err
	}
	out := make([]byte, len(ct))
	cipher.NewCTR(block, iv).XORKeyStream(out, ct)
	return string(out), nil
}
