package rclone

import (
	"reflect"
	"strings"
	"testing"
)

func TestDefaultOptionsArgs(t *testing.T) {
	args, err := DefaultOptions().Args("/src", "dst:/dst")
	if err != nil {
		t.Fatalf("Args error: %v", err)
	}
	want := []string{
		"copy", "/src", "dst:/dst",
		"--metadata", "--links", "--create-empty-src-dirs",
		"--transfers", "16", "--checkers", "8",
		"--s3-upload-cutoff", "100M", "--s3-chunk-size", "16M",
	}
	if !reflect.DeepEqual(args, want) {
		t.Fatalf("args = %#v\nwant = %#v", args, want)
	}
}

func TestObjectOptions(t *testing.T) {
	o := ObjectOptions()
	if o.CreateEmptySrcDirs {
		t.Fatal("ObjectOptions 默认不应创建空目录")
	}
	args, err := o.Args("a:", "b:")
	if err != nil {
		t.Fatal(err)
	}
	joined := strings.Join(args, " ")
	if strings.Contains(joined, "--create-empty-src-dirs") {
		t.Fatalf("unexpected create-empty-src-dirs: %s", joined)
	}
	if !strings.Contains(joined, "--metadata") {
		t.Fatalf("expected --metadata: %s", joined)
	}
}

func TestOptionsAllFlags(t *testing.T) {
	o := Options{
		Operation: OpSync,
		Transfers: 64,
		Checkers:  32,
		Metadata:  true,
		Links:     LinksFollow,
		Filter: Filter{
			Include: []string{"*.txt", "docs/**"},
			Exclude: []string{"*.tmp", ".snapshot/"},
			MinSize: "64K",
			MaxSize: "1G",
			MinAge:  "1d",
			MaxAge:  "30d",
		},
		CreateEmptySrcDirs:  true,
		S3StorageClass:      StorageClassStandardIA,
		S3UploadCutoff:      "100M",
		S3ChunkSize:         "16M",
		S3UploadConcurrency: 4,
		S3NoCheckBucket:     true,
		S3DirectoryMarkers:  true,
		StatsInterval:       "1s",
		JSONLog:             true,
		LogLevel:            "INFO",
		BandwidthLimit:      "10M",
		ConfigFile:          "/etc/rclone.conf",
		Retries:             3,
		LowLevelRetries:     10,
		DryRun:              true,
		ExtraArgs:           []string{"--fast-list"},
	}
	args, err := o.Args("src:", "dst:")
	if err != nil {
		t.Fatal(err)
	}
	want := []string{
		"sync", "src:", "dst:",
		"--include", "*.txt", "--include", "docs/**",
		"--exclude", "*.tmp", "--exclude", ".snapshot/",
		"--min-size", "64K", "--max-size", "1G", "--min-age", "1d", "--max-age", "30d",
		"--metadata", "--copy-links", "--create-empty-src-dirs",
		"--transfers", "64", "--checkers", "32",
		"--s3-storage-class", "STANDARD_IA",
		"--s3-upload-cutoff", "100M", "--s3-chunk-size", "16M",
		"--s3-upload-concurrency", "4",
		"--s3-no-check-bucket", "--s3-directory-markers",
		"--bwlimit", "10M", "--retries", "3", "--low-level-retries", "10",
		"--dry-run", "--config", "/etc/rclone.conf",
		"--stats", "1s", "--use-json-log", "--log-level", "INFO",
		"--fast-list",
	}
	if !reflect.DeepEqual(args, want) {
		t.Fatalf("args mismatch:\n got: %#v\nwant: %#v", args, want)
	}
}

func TestOptionsValidateErrors(t *testing.T) {
	cases := []struct {
		name string
		opt  Options
	}{
		{"bad op", Options{Operation: "invalid"}},
		{"transfers high", Options{Operation: OpCopy, Transfers: 65}},
		{"transfers negative", Options{Operation: OpCopy, Transfers: -1}},
		{"checkers high", Options{Operation: OpCopy, Checkers: 257}},
		{"bad links", Options{Operation: OpCopy, Links: "bad"}},
		{"bad storage class", Options{Operation: OpCopy, S3StorageClass: "GLACIER_FOO"}},
		{"bad cutoff", Options{Operation: OpCopy, S3UploadCutoff: "abc"}},
		{"bad chunk", Options{Operation: OpCopy, S3ChunkSize: "10X"}},
		{"negative concurrency", Options{Operation: OpCopy, S3UploadConcurrency: -1}},
		{"negative retries", Options{Operation: OpCopy, Retries: -1}},
		{"negative low retries", Options{Operation: OpCopy, LowLevelRetries: -2}},
	}
	for _, tc := range cases {
		if err := tc.opt.Validate(); err == nil {
			t.Errorf("%s: expected error", tc.name)
		}
	}
}

func TestOptionsValidateOK(t *testing.T) {
	o := DefaultOptions()
	if err := o.Validate(); err != nil {
		t.Fatalf("default options invalid: %v", err)
	}
	if _, err := o.Args("", "dst"); err == nil {
		t.Fatal("empty src should error")
	}
	if _, err := o.Args("src", ""); err == nil {
		t.Fatal("empty dst should error")
	}
}

func TestParseSize(t *testing.T) {
	cases := []struct {
		in   string
		want int64
		ok   bool
	}{
		{"0", 0, true},
		{"100M", 100 << 20, true},
		{"100Mi", 100 << 20, true},
		{"100MB", 100 << 20, true},
		{"16m", 16 << 20, true},
		{"512K", 512 << 10, true},
		{"1G", 1 << 30, true},
		{"1g", 1 << 30, true},
		{"2T", 2 << 40, true},
		{"1P", 1 << 50, true},
		{" 64k ", 64 << 10, true},
		{"", 0, false},
		{"M", 0, false},
		{"12X", 0, false},
		{"-1M", 0, false},
	}
	for _, tc := range cases {
		got, err := ParseSize(tc.in)
		if tc.ok && err != nil {
			t.Errorf("ParseSize(%q) error: %v", tc.in, err)
		}
		if !tc.ok && err == nil {
			t.Errorf("ParseSize(%q) expected error", tc.in)
		}
		if tc.ok && got != tc.want {
			t.Errorf("ParseSize(%q) = %d, want %d", tc.in, got, tc.want)
		}
	}
}
