package rclone

import (
	"fmt"
	"strconv"
	"strings"
)

// Operation 是 rclone 的传输操作类型。
type Operation string

const (
	OpCopy Operation = "copy"
	OpSync Operation = "sync"
	OpMove Operation = "move"
)

// LinkMode 控制符号链接处理策略（ST-06：按链接本身复制）。
type LinkMode string

const (
	// LinksSkip 跳过符号链接（rclone 默认，不满足 ST-06）。
	LinksSkip LinkMode = ""
	// LinksTranslate 使用 -l/--links 将符号链接按链接本身（.rclonelink）复制。
	LinksTranslate LinkMode = "links"
	// LinksFollow 使用 -L/--copy-links 跟随链接复制目标内容（不满足“按链接本身复制”）。
	LinksFollow LinkMode = "copy-links"
)

// S3 存储类型（ST-06：标准、低频访问存储类型按同名类型映射）。
const (
	StorageClassStandard   = "STANDARD"
	StorageClassStandardIA = "STANDARD_IA"
)

// 允许的 S3 存储类型（rclone --s3-storage-class 取值，各家云同名映射）。
var allowedStorageClasses = map[string]bool{
	"STANDARD":            true,
	"STANDARD_IA":         true,
	"ONEZONE_IA":          true,
	"REDUCED_REDUNDANCY":  true,
	"INTELLIGENT_TIERING": true,
	"GLACIER":             true,
	"GLACIER_IR":          true,
	"DEEP_ARCHIVE":        true,
}

// Filter 对应 ST-03 的过滤规则（glob 包含 / 排除、修改时间范围、大小范围）。
type Filter struct {
	Include []string
	Exclude []string
	MinSize string
	MaxSize string
	MinAge  string
	MaxAge  string
}

// Options 是一次 rclone 传输的参数集合。
type Options struct {
	Operation Operation

	Transfers int // 并发传输数 1-64（ST-04；0 表示使用 rclone 默认）
	Checkers  int // 并发校验数（0 表示使用 rclone 默认）

	Metadata           bool     // --metadata / -M：保留元数据（对象属性、POSIX 属性）
	Links              LinkMode // 符号链接策略
	CreateEmptySrcDirs bool     // --create-empty-src-dirs：保留空目录

	// S3 相关参数
	S3StorageClass      string // --s3-storage-class
	S3UploadCutoff      string // --s3-upload-cutoff，ST-04 要求 >= 100 MB 分片
	S3ChunkSize         string // --s3-chunk-size
	S3UploadConcurrency int    // --s3-upload-concurrency
	S3NoCheckBucket     bool   // --s3-no-check-bucket
	S3DirectoryMarkers  bool   // --s3-directory-markers：为空目录创建 0 字节目录标记对象

	Filter Filter

	// 日志与进度（配合 ProgressTracker）
	StatsInterval string // --stats，如 1s
	JSONLog       bool   // --use-json-log
	LogLevel      string // --log-level，如 INFO

	// 其他
	BandwidthLimit  string // --bwlimit，如 10M / off
	ConfigFile      string // --config
	Retries         int    // --retries（0 表示使用 rclone 默认）
	LowLevelRetries int    // --low-level-retries（0 表示使用 rclone 默认）
	DryRun          bool   // --dry-run
	ExtraArgs       []string
}

// DefaultOptions 返回 T0-09 验证通过的默认参数：
// 保留元数据与符号链接、创建空目录、>=100 MB 触发分片上传。
func DefaultOptions() Options {
	return Options{
		Operation:          OpCopy,
		Transfers:          16,
		Checkers:           8,
		Metadata:           true,
		Links:              LinksTranslate,
		CreateEmptySrcDirs: true,
		S3UploadCutoff:     "100M",
		S3ChunkSize:        "16M",
	}
}

// ObjectOptions 返回对象存储迁移的默认参数（目标为对象存储时不需要空目录参数）。
func ObjectOptions() Options {
	o := DefaultOptions()
	o.CreateEmptySrcDirs = false
	return o
}

// Validate 校验参数取值。
func (o Options) Validate() error {
	if o.Operation != OpCopy && o.Operation != OpSync && o.Operation != OpMove {
		return fmt.Errorf("rclone: 不支持的 Operation %q", o.Operation)
	}
	if o.Transfers < 0 || o.Transfers > 64 {
		return fmt.Errorf("rclone: transfers 须在 1-64 之间，当前 %d", o.Transfers)
	}
	if o.Checkers < 0 || o.Checkers > 256 {
		return fmt.Errorf("rclone: checkers 须在 1-256 之间，当前 %d", o.Checkers)
	}
	switch o.Links {
	case LinksSkip, LinksTranslate, LinksFollow:
	default:
		return fmt.Errorf("rclone: 不支持的符号链接策略 %q", o.Links)
	}
	if o.S3StorageClass != "" && !allowedStorageClasses[o.S3StorageClass] {
		return fmt.Errorf("rclone: 不支持的 S3 存储类 %q", o.S3StorageClass)
	}
	for name, v := range map[string]string{
		"S3UploadCutoff": o.S3UploadCutoff,
		"S3ChunkSize":    o.S3ChunkSize,
	} {
		if v == "" {
			continue
		}
		if _, err := ParseSize(v); err != nil {
			return fmt.Errorf("rclone: %s 无效: %w", name, err)
		}
	}
	if o.S3UploadConcurrency < 0 {
		return fmt.Errorf("rclone: S3UploadConcurrency 不能为负")
	}
	if o.Retries < 0 || o.LowLevelRetries < 0 {
		return fmt.Errorf("rclone: 重试次数不能为负")
	}
	for _, pair := range [][2]string{
		{"MinSize", o.Filter.MinSize}, {"MaxSize", o.Filter.MaxSize},
		{"MinAge", o.Filter.MinAge}, {"MaxAge", o.Filter.MaxAge},
	} {
		if pair[1] != "" && strings.TrimSpace(pair[1]) == "" {
			return fmt.Errorf("rclone: 过滤参数 %s 为空", pair[0])
		}
	}
	return nil
}

// ParseSize 解析 rclone 大小（如 100M、16Mi、512K、1G），返回字节数。
// 按 rclone 约定：1K = 1024。
func ParseSize(s string) (int64, error) {
	s = strings.TrimSpace(s)
	if s == "" {
		return 0, fmt.Errorf("空大小")
	}
	i := 0
	for i < len(s) && s[i] >= '0' && s[i] <= '9' {
		i++
	}
	if i == 0 {
		return 0, fmt.Errorf("缺少数字: %q", s)
	}
	n, err := strconv.ParseInt(s[:i], 10, 64)
	if err != nil {
		return 0, err
	}
	suffix := strings.ToLower(strings.TrimSpace(s[i:]))
	suffix = strings.TrimSuffix(suffix, "b")
	suffix = strings.TrimSuffix(suffix, "i")
	var mult int64 = 1
	switch suffix {
	case "":
	case "k":
		mult = 1 << 10
	case "m":
		mult = 1 << 20
	case "g":
		mult = 1 << 30
	case "t":
		mult = 1 << 40
	case "p":
		mult = 1 << 50
	default:
		return 0, fmt.Errorf("未知大小后缀: %q", s)
	}
	return n * mult, nil
}

// Args 生成 rclone 子命令参数（不含可执行文件名）。
func (o Options) Args(src, dst string) ([]string, error) {
	if err := o.Validate(); err != nil {
		return nil, err
	}
	if src == "" || dst == "" {
		return nil, fmt.Errorf("rclone: 源与目标不能为空")
	}
	args := []string{string(o.Operation), src, dst}
	args = append(args, o.filterArgs()...)
	if o.Metadata {
		args = append(args, "--metadata")
	}
	switch o.Links {
	case LinksTranslate:
		args = append(args, "--links")
	case LinksFollow:
		args = append(args, "--copy-links")
	}
	if o.CreateEmptySrcDirs {
		args = append(args, "--create-empty-src-dirs")
	}
	if o.Transfers > 0 {
		args = append(args, "--transfers", strconv.Itoa(o.Transfers))
	}
	if o.Checkers > 0 {
		args = append(args, "--checkers", strconv.Itoa(o.Checkers))
	}
	if o.S3StorageClass != "" {
		args = append(args, "--s3-storage-class", o.S3StorageClass)
	}
	if o.S3UploadCutoff != "" {
		args = append(args, "--s3-upload-cutoff", o.S3UploadCutoff)
	}
	if o.S3ChunkSize != "" {
		args = append(args, "--s3-chunk-size", o.S3ChunkSize)
	}
	if o.S3UploadConcurrency > 0 {
		args = append(args, "--s3-upload-concurrency", strconv.Itoa(o.S3UploadConcurrency))
	}
	if o.S3NoCheckBucket {
		args = append(args, "--s3-no-check-bucket")
	}
	if o.S3DirectoryMarkers {
		args = append(args, "--s3-directory-markers")
	}
	if o.BandwidthLimit != "" {
		args = append(args, "--bwlimit", o.BandwidthLimit)
	}
	if o.Retries > 0 {
		args = append(args, "--retries", strconv.Itoa(o.Retries))
	}
	if o.LowLevelRetries > 0 {
		args = append(args, "--low-level-retries", strconv.Itoa(o.LowLevelRetries))
	}
	if o.DryRun {
		args = append(args, "--dry-run")
	}
	if o.ConfigFile != "" {
		args = append(args, "--config", o.ConfigFile)
	}
	args = append(args, o.LogArgs()...)
	args = append(args, o.ExtraArgs...)
	return args, nil
}

func (o Options) filterArgs() []string {
	var args []string
	for _, p := range o.Filter.Include {
		args = append(args, "--include", p)
	}
	for _, p := range o.Filter.Exclude {
		args = append(args, "--exclude", p)
	}
	if o.Filter.MinSize != "" {
		args = append(args, "--min-size", o.Filter.MinSize)
	}
	if o.Filter.MaxSize != "" {
		args = append(args, "--max-size", o.Filter.MaxSize)
	}
	if o.Filter.MinAge != "" {
		args = append(args, "--min-age", o.Filter.MinAge)
	}
	if o.Filter.MaxAge != "" {
		args = append(args, "--max-age", o.Filter.MaxAge)
	}
	return args
}

// LogArgs 返回日志与进度相关参数。
func (o Options) LogArgs() []string {
	var args []string
	if o.StatsInterval != "" {
		args = append(args, "--stats", o.StatsInterval)
	}
	if o.JSONLog {
		args = append(args, "--use-json-log")
	}
	if o.LogLevel != "" {
		args = append(args, "--log-level", o.LogLevel)
	}
	return args
}
