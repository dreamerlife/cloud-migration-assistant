package cloud

import (
	"errors"
	"strings"
	"testing"
)

func mapEnv(m map[string]string) func(string) string {
	return func(k string) string { return m[k] }
}

func TestLoadCredentialsFromPrimaryAndAliases(t *testing.T) {
	cases := []struct {
		name string
		kind ProviderKind
		env  map[string]string
		want Credentials
	}{
		{
			name: "aliyun primary",
			kind: ProviderAliyun,
			env: map[string]string{
				"ALIYUN_ACCESS_KEY_ID":     "ak1",
				"ALIYUN_ACCESS_KEY_SECRET": "sk1",
				"ALIYUN_REGION_ID":         "cn-hangzhou",
			},
			want: Credentials{Provider: ProviderAliyun, AccessKey: "ak1", SecretKey: "sk1", Region: "cn-hangzhou"},
		},
		{
			name: "aliyun alias",
			kind: ProviderAliyun,
			env: map[string]string{
				"ALIBABA_CLOUD_ACCESS_KEY_ID":     "ak2",
				"ALIBABA_CLOUD_ACCESS_KEY_SECRET": "sk2",
				"ALIBABA_CLOUD_REGION_ID":         "cn-beijing",
			},
			want: Credentials{Provider: ProviderAliyun, AccessKey: "ak2", SecretKey: "sk2", Region: "cn-beijing"},
		},
		{
			name: "huawei primary with project",
			kind: ProviderHuawei,
			env: map[string]string{
				"HUAWEI_ACCESS_KEY": "ak3",
				"HUAWEI_SECRET_KEY": "sk3",
				"HUAWEI_REGION":     "cn-north-4",
				"HUAWEI_PROJECT_ID": "proj3",
			},
			want: Credentials{Provider: ProviderHuawei, AccessKey: "ak3", SecretKey: "sk3", Region: "cn-north-4", ProjectID: "proj3"},
		},
		{
			name: "huawei alias",
			kind: ProviderHuawei,
			env: map[string]string{
				"HUAWEICLOUD_SDK_AK":         "ak4",
				"HUAWEICLOUD_SDK_SK":         "sk4",
				"HUAWEICLOUD_SDK_REGION":     "cn-east-3",
				"HUAWEICLOUD_SDK_PROJECT_ID": "proj4",
			},
			want: Credentials{Provider: ProviderHuawei, AccessKey: "ak4", SecretKey: "sk4", Region: "cn-east-3", ProjectID: "proj4"},
		},
		{
			name: "tencent primary",
			kind: ProviderTencent,
			env: map[string]string{
				"TENCENT_SECRET_ID":  "ak5",
				"TENCENT_SECRET_KEY": "sk5",
				"TENCENT_REGION":     "ap-guangzhou",
			},
			want: Credentials{Provider: ProviderTencent, AccessKey: "ak5", SecretKey: "sk5", Region: "ap-guangzhou"},
		},
		{
			name: "tencent alias",
			kind: ProviderTencent,
			env: map[string]string{
				"TENCENTCLOUD_SECRET_ID":  "ak6",
				"TENCENTCLOUD_SECRET_KEY": "sk6",
				"TENCENTCLOUD_REGION":     "ap-shanghai",
			},
			want: Credentials{Provider: ProviderTencent, AccessKey: "ak6", SecretKey: "sk6", Region: "ap-shanghai"},
		},
		{
			name: "ctyun primary",
			kind: ProviderCtyun,
			env: map[string]string{
				"CTYUN_ACCESS_KEY": "ak7",
				"CTYUN_SECRET_KEY": "sk7",
				"CTYUN_REGION":     "200000001790",
			},
			want: Credentials{Provider: ProviderCtyun, AccessKey: "ak7", SecretKey: "sk7", Region: "200000001790"},
		},
		{
			name: "ctyun alias",
			kind: ProviderCtyun,
			env: map[string]string{
				"CTYUN_AK":     "ak8",
				"CTYUN_SK":     "sk8",
				"CTYUN_REGION": "200000001791",
			},
			want: Credentials{Provider: ProviderCtyun, AccessKey: "ak8", SecretKey: "sk8", Region: "200000001791"},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got, err := LoadCredentialsFrom(mapEnv(tc.env), tc.kind)
			if err != nil {
				t.Fatalf("unexpected error: %v", err)
			}
			if got != tc.want {
				t.Fatalf("got %+v, want %+v", got, tc.want)
			}
		})
	}
}

func TestLoadCredentialsMissingListsOnlyEnvNames(t *testing.T) {
	_, err := LoadCredentialsFrom(mapEnv(nil), ProviderAliyun)
	if err == nil {
		t.Fatal("expected error")
	}
	var missing *MissingEnvError
	if !errors.As(err, &missing) {
		t.Fatalf("expected MissingEnvError, got %T: %v", err, err)
	}
	if missing.Provider != ProviderAliyun || len(missing.Fields) != 3 {
		t.Fatalf("unexpected missing: %+v", missing)
	}
	msg := err.Error()
	if !strings.Contains(msg, "ALIYUN_ACCESS_KEY_ID") || !strings.Contains(msg, "ALIYUN_REGION_ID") {
		t.Fatalf("missing env names not in error: %s", msg)
	}
}

func TestLoadCredentialsHuaweiProjectIDOptional(t *testing.T) {
	env := map[string]string{
		"HUAWEI_ACCESS_KEY": "ak",
		"HUAWEI_SECRET_KEY": "sk",
		"HUAWEI_REGION":     "cn-north-4",
	}
	got, err := LoadCredentialsFrom(mapEnv(env), ProviderHuawei)
	if err != nil {
		t.Fatalf("unexpected error when project id unset: %v", err)
	}
	if got.ProjectID != "" || got.Region != "cn-north-4" {
		t.Fatalf("unexpected creds: %+v", got)
	}
	env["HUAWEI_PROJECT_ID"] = "proj-1"
	got, err = LoadCredentialsFrom(mapEnv(env), ProviderHuawei)
	if err != nil || got.ProjectID != "proj-1" {
		t.Fatalf("project id not loaded: %+v err=%v", got, err)
	}
}

func TestLoadCredentialsUnknownProvider(t *testing.T) {
	if _, err := LoadCredentialsFrom(mapEnv(nil), ProviderKind("unknown")); err == nil {
		t.Fatal("expected error for unknown provider")
	}
}

func TestCredentialsStringMasksSecrets(t *testing.T) {
	c := Credentials{
		Provider:  ProviderTencent,
		AccessKey: "AKIDSUPERSECRET",
		SecretKey: "SKSECRETVALUE",
		Region:    "ap-guangzhou",
		ProjectID: "proj-1",
	}
	s := c.String()
	if strings.Contains(s, c.AccessKey) || strings.Contains(s, c.SecretKey) {
		t.Fatalf("credentials string leaks secret: %s", s)
	}
	if !strings.Contains(s, "ap-guangzhou") || !strings.Contains(s, "***") {
		t.Fatalf("unexpected credentials string: %s", s)
	}
	if MaskSecret("") != "(unset)" || MaskSecret("x") != "***" {
		t.Fatal("MaskSecret mismatch")
	}
	if got := GenerateEnvSpec(ProviderTencent).AccessKey.String(); !strings.Contains(got, "TENCENT_SECRET_ID") {
		t.Fatalf("env spec mismatch: %s", got)
	}
	if GenerateEnvSpec("bogus").AccessKey.Name != "" {
		t.Fatal("expected empty spec for unknown provider")
	}
}
