package rclone

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// HTTPDoer 是 *http.Client 的最小接口，便于测试注入。
type HTTPDoer interface {
	Do(req *http.Request) (*http.Response, error)
}

// RCClient 调用 rclone rcd 的远程控制（JSON-RPC over HTTP）接口。
type RCClient struct {
	BaseURL  string
	HTTP     HTTPDoer
	User     string
	Password string
}

func (c *RCClient) doer() HTTPDoer {
	if c != nil && c.HTTP != nil {
		return c.HTTP
	}
	return http.DefaultClient
}

// RCError 表示 rclone rc 返回的非 2xx 响应或错误体。
type RCError struct {
	Path   string
	Status int
	Body   string
}

func (e *RCError) Error() string {
	return fmt.Sprintf("rclone rc %s 失败（HTTP %d）: %s", e.Path, e.Status, strings.TrimSpace(e.Body))
}

func (c *RCClient) call(ctx context.Context, path string, params, out any) error {
	if c == nil || c.BaseURL == "" {
		return fmt.Errorf("rclone rc: BaseURL 为空")
	}
	body, err := json.Marshal(params)
	if err != nil {
		return err
	}
	url := strings.TrimRight(c.BaseURL, "/") + path
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	if c.User != "" || c.Password != "" {
		req.SetBasicAuth(c.User, c.Password)
	}
	resp, err := c.doer().Do(req)
	if err != nil {
		return fmt.Errorf("rclone rc %s: %w", path, err)
	}
	defer func() { _ = resp.Body.Close() }()
	respBody, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return &RCError{Path: path, Status: resp.StatusCode, Body: string(respBody)}
	}
	if out != nil && len(bytes.TrimSpace(respBody)) > 0 {
		if err := json.Unmarshal(respBody, out); err != nil {
			return fmt.Errorf("rclone rc %s 响应解析失败: %w", path, err)
		}
	}
	return nil
}

// StartCopy 调用 /sync/copy 启动异步复制，返回 jobid。
func (c *RCClient) StartCopy(ctx context.Context, srcFs, dstFs string, extra map[string]string) (int64, error) {
	params := map[string]any{"srcFs": srcFs, "dstFs": dstFs}
	for k, v := range extra {
		params[k] = v
	}
	var out struct {
		JobID int64 `json:"jobid"`
	}
	if err := c.call(ctx, "/sync/copy", params, &out); err != nil {
		return 0, err
	}
	return out.JobID, nil
}

// StartSync 调用 /sync/sync 启动异步同步（会删除目标多余文件）。
func (c *RCClient) StartSync(ctx context.Context, srcFs, dstFs string, extra map[string]string) (int64, error) {
	params := map[string]any{"srcFs": srcFs, "dstFs": dstFs}
	for k, v := range extra {
		params[k] = v
	}
	var out struct {
		JobID int64 `json:"jobid"`
	}
	if err := c.call(ctx, "/sync/sync", params, &out); err != nil {
		return 0, err
	}
	return out.JobID, nil
}

// JobStatus 是 /job/status 的返回。
type JobStatus struct {
	ID       int64   `json:"id"`
	Finished bool    `json:"finished"`
	Success  bool    `json:"success"`
	Error    string  `json:"error"`
	Duration float64 `json:"duration"`
}

// JobStatus 查询任务状态。
func (c *RCClient) JobStatus(ctx context.Context, jobID int64) (JobStatus, error) {
	var out JobStatus
	err := c.call(ctx, "/job/status", map[string]any{"jobid": jobID}, &out)
	if err != nil {
		return JobStatus{}, err
	}
	return out, nil
}

// WaitJob 轮询直到任务完成或 ctx 取消。interval <= 0 时使用 200ms。
func (c *RCClient) WaitJob(ctx context.Context, jobID int64, interval time.Duration) (JobStatus, error) {
	if interval <= 0 {
		interval = 500 * time.Millisecond
	}
	for {
		st, err := c.JobStatus(ctx, jobID)
		if err != nil {
			return JobStatus{}, err
		}
		if st.Finished {
			if !st.Success {
				return st, fmt.Errorf("rclone rc 任务 %d 失败: %s", jobID, st.Error)
			}
			return st, nil
		}
		select {
		case <-ctx.Done():
			return st, ctx.Err()
		case <-time.After(interval):
		}
	}
}

// StopJob 停止任务。
func (c *RCClient) StopJob(ctx context.Context, jobID int64) error {
	return c.call(ctx, "/job/stop", map[string]any{"jobid": jobID}, nil)
}

// CoreStats 获取当前全局统计。
func (c *RCClient) CoreStats(ctx context.Context) (Stats, error) {
	var out Stats
	if err := c.call(ctx, "/core/stats", map[string]any{}, &out); err != nil {
		return Stats{}, err
	}
	return out, nil
}

// ListItem 是 /operations/list 返回的单个条目。
type ListItem struct {
	Path     string `json:"Path"`
	Name     string `json:"Name"`
	Size     int64  `json:"Size"`
	ModTime  string `json:"ModTime"`
	IsDir    bool   `json:"IsDir"`
	MimeType string `json:"MimeType"`
}

// List 列出 fs 下 remote 目录条目。
func (c *RCClient) List(ctx context.Context, fs, remote string) ([]ListItem, error) {
	var out struct {
		List []ListItem `json:"list"`
	}
	if err := c.call(ctx, "/operations/list", map[string]any{"fs": fs, "remote": remote}, &out); err != nil {
		return nil, err
	}
	return out.List, nil
}

// BwLimit 设置带宽上限（rate 例如 "10M"、"off"）。
func (c *RCClient) BwLimit(ctx context.Context, rate string) error {
	return c.call(ctx, "/core/bwlimit", map[string]any{"rate": rate}, nil)
}
