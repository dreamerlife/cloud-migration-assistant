package main

import (
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// instanceFileName 工作目录中保存 Agent 安装实例标识的文件；远程卸载时随工作目录一并清理。
const instanceFileName = "instance"

// loadOrCreateInstanceID 读取工作目录中持久化的实例标识；缺失、损坏或无法写入时生成新标识。
// 无工作目录（自测/验证）时返回进程内临时标识。
func loadOrCreateInstanceID(workDir string) string {
	if workDir == "" {
		return newInstanceID()
	}
	path := filepath.Join(workDir, instanceFileName)
	if data, err := os.ReadFile(path); err == nil {
		id := strings.TrimSpace(string(data))
		if validInstanceID(id) {
			return id
		}
	}
	id := newInstanceID()
	if err := os.MkdirAll(workDir, 0o700); err != nil {
		log.Printf("agent: create work directory for instance id: %v", err)
		return id
	}
	if err := os.WriteFile(path, []byte(id), 0o600); err != nil {
		log.Printf("agent: persist instance id: %v", err)
	}
	return id
}

func newInstanceID() string {
	buf := make([]byte, 16)
	if _, err := rand.Read(buf); err != nil {
		return fmt.Sprintf("%d-%d", time.Now().UnixNano(), os.Getpid())
	}
	return hex.EncodeToString(buf)
}

func validInstanceID(id string) bool {
	if len(id) != 32 {
		return false
	}
	_, err := hex.DecodeString(id)
	return err == nil
}
