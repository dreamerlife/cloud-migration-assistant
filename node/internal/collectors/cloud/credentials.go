package cloud

import (
	"errors"
	"fmt"
	"os"
	"strings"
)

// Credentials 云平台只读凭据。只从环境变量读取，不写入文件与日志。
type Credentials struct {
	Provider  ProviderKind
	AccessKey string
	SecretKey string
	Region    string
	// ProjectID 仅华为云需要（IAM 项目 ID）。
	ProjectID string
}

// String 返回脱敏描述，避免凭据进入日志与错误信息。
func (c Credentials) String() string {
	return fmt.Sprintf("Credentials{provider=%s, region=%s, access_key=%s, secret_key=%s, project_id=%s}",
		c.Provider, c.Region, MaskSecret(c.AccessKey), MaskSecret(c.SecretKey), c.ProjectID)
}

// MaskSecret 隐藏密钥值，只保留是否配置。
func MaskSecret(s string) string {
	if s == "" {
		return "(unset)"
	}
	return "***"
}

// EnvField 描述一个环境变量及其可选别名（按优先级排列）。
type EnvField struct {
	Name     string
	Aliases  []string
	Required bool
}

// String 返回主名称与别名，用于错误提示（不含值）。
func (f EnvField) String() string {
	names := append([]string{f.Name}, f.Aliases...)
	return strings.Join(names, " / ")
}

// EnvSpec 某厂商凭据所需的环境变量名集合。
type EnvSpec struct {
	Provider  ProviderKind
	AccessKey EnvField
	SecretKey EnvField
	Region    EnvField
	ProjectID EnvField
}

// MissingEnvError 缺失环境变量错误，只包含变量名。
type MissingEnvError struct {
	Provider ProviderKind
	Fields   []string
}

func (e *MissingEnvError) Error() string {
	return fmt.Sprintf("cloud %s credentials: missing required environment variable(s): %s",
		e.Provider, strings.Join(e.Fields, ", "))
}

// ErrEmptyCredential 空凭据值错误。
var ErrEmptyCredential = errors.New("cloud credentials: empty credential value")

// GenerateEnvSpec 返回某厂商文档化的环境变量命名（主名称 + 兼容别名）。
func GenerateEnvSpec(kind ProviderKind) EnvSpec {
	switch kind {
	case ProviderAliyun:
		return EnvSpec{
			Provider: kind,
			AccessKey: EnvField{
				Name:     "ALIYUN_ACCESS_KEY_ID",
				Aliases:  []string{"ALIBABA_CLOUD_ACCESS_KEY_ID", "ALICLOUD_ACCESS_KEY_ID", "ALICLOUD_ACCESS_KEY"},
				Required: true,
			},
			SecretKey: EnvField{
				Name:     "ALIYUN_ACCESS_KEY_SECRET",
				Aliases:  []string{"ALIBABA_CLOUD_ACCESS_KEY_SECRET", "ALICLOUD_ACCESS_KEY_SECRET", "ALICLOUD_SECRET_KEY"},
				Required: true,
			},
			Region: EnvField{
				Name:     "ALIYUN_REGION_ID",
				Aliases:  []string{"ALIBABA_CLOUD_REGION_ID", "ALICLOUD_REGION_ID", "ALICLOUD_REGION"},
				Required: true,
			},
		}
	case ProviderHuawei:
		return EnvSpec{
			Provider: kind,
			AccessKey: EnvField{
				Name:     "HUAWEI_ACCESS_KEY",
				Aliases:  []string{"HUAWEICLOUD_SDK_AK", "HUAWEI_AK", "HW_ACCESS_KEY"},
				Required: true,
			},
			SecretKey: EnvField{
				Name:     "HUAWEI_SECRET_KEY",
				Aliases:  []string{"HUAWEICLOUD_SDK_SK", "HUAWEI_SK", "HW_SECRET_KEY"},
				Required: true,
			},
			Region: EnvField{
				Name:     "HUAWEI_REGION",
				Aliases:  []string{"HUAWEICLOUD_SDK_REGION", "HUAWEI_REGION_ID", "HW_REGION"},
				Required: true,
			},
			ProjectID: EnvField{
				Name:     "HUAWEI_PROJECT_ID",
				Aliases:  []string{"HUAWEICLOUD_SDK_PROJECT_ID", "HUAWEICLOUD_PROJECT_ID", "HW_PROJECT_ID"},
				Required: false, // 未设置时由华为 Provider 通过 IAM 项目查询接口自动获取
			},
		}
	case ProviderTencent:
		return EnvSpec{
			Provider: kind,
			AccessKey: EnvField{
				Name:     "TENCENT_SECRET_ID",
				Aliases:  []string{"TENCENTCLOUD_SECRET_ID", "TENCENT_ACCESS_KEY_ID", "TENCENTCLOUD_SECRETID"},
				Required: true,
			},
			SecretKey: EnvField{
				Name:     "TENCENT_SECRET_KEY",
				Aliases:  []string{"TENCENTCLOUD_SECRET_KEY", "TENCENT_ACCESS_KEY_SECRET", "TENCENTCLOUD_SECRETKEY"},
				Required: true,
			},
			Region: EnvField{
				Name:     "TENCENT_REGION",
				Aliases:  []string{"TENCENTCLOUD_REGION", "TENCENT_REGION_ID", "TENCENTCLOUD_REGION_ID"},
				Required: true,
			},
		}
	case ProviderCtyun:
		return EnvSpec{
			Provider: kind,
			AccessKey: EnvField{
				Name:     "CTYUN_ACCESS_KEY",
				Aliases:  []string{"CTYUN_AK", "CTYUN_ACCESS_KEY_ID"},
				Required: true,
			},
			SecretKey: EnvField{
				Name:     "CTYUN_SECRET_KEY",
				Aliases:  []string{"CTYUN_SK", "CTYUN_ACCESS_KEY_SECRET"},
				Required: true,
			},
			Region: EnvField{
				Name:     "CTYUN_REGION",
				Aliases:  []string{"CTYUN_REGION_ID"},
				Required: true,
			},
		}
	default:
		return EnvSpec{Provider: kind}
	}
}

// LoadCredentials 从进程环境变量读取凭据。
func LoadCredentials(kind ProviderKind) (Credentials, error) {
	return LoadCredentialsFrom(os.Getenv, kind)
}

// LoadCredentialsFrom 从注入的 getenv 读取凭据，便于单元测试。
func LoadCredentialsFrom(getenv func(string) string, kind ProviderKind) (Credentials, error) {
	if getenv == nil {
		getenv = os.Getenv
	}
	spec := GenerateEnvSpec(kind)
	if spec.AccessKey.Name == "" {
		return Credentials{}, fmt.Errorf("cloud credentials: unknown provider %q", kind)
	}
	var missing []string
	ak := lookupEnv(getenv, spec.AccessKey, &missing)
	sk := lookupEnv(getenv, spec.SecretKey, &missing)
	region := lookupEnv(getenv, spec.Region, &missing)
	projectID := ""
	if spec.ProjectID.Name != "" {
		projectID = lookupEnv(getenv, spec.ProjectID, &missing)
	}
	if len(missing) > 0 {
		return Credentials{}, &MissingEnvError{Provider: kind, Fields: missing}
	}
	if ak == "" || sk == "" || region == "" || (spec.ProjectID.Required && projectID == "") {
		return Credentials{}, fmt.Errorf("%w (provider=%s)", ErrEmptyCredential, kind)
	}
	return Credentials{
		Provider:  kind,
		AccessKey: ak,
		SecretKey: sk,
		Region:    region,
		ProjectID: projectID,
	}, nil
}

func lookupEnv(getenv func(string) string, field EnvField, missing *[]string) string {
	for _, name := range append([]string{field.Name}, field.Aliases...) {
		if v := strings.TrimSpace(getenv(name)); v != "" {
			return v
		}
	}
	if field.Required {
		*missing = append(*missing, field.String())
	}
	return ""
}
