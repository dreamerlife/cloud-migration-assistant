package cloud

import (
	"context"
	"errors"
	"testing"
)

func TestPaginateCollectsAllPages(t *testing.T) {
	pages := map[string]struct {
		items []int
		next  string
	}{
		"":   {[]int{1, 2}, "p2"},
		"p2": {[]int{3}, "p3"},
		"p3": {[]int{4, 5}, ""},
	}
	var tokens []string
	out, err := Paginate(context.Background(), 10, func(ctx context.Context, token string) ([]int, string, error) {
		tokens = append(tokens, token)
		p := pages[token]
		return p.items, p.next, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(out) != 5 || out[4] != 5 {
		t.Fatalf("unexpected items: %v", out)
	}
	if len(tokens) != 3 {
		t.Fatalf("unexpected tokens: %v", tokens)
	}
}

func TestPaginateErrors(t *testing.T) {
	// 重复 token 检测
	_, err := Paginate(context.Background(), 10, func(ctx context.Context, token string) ([]int, string, error) {
		return []int{1}, "same", nil
	})
	if !errors.Is(err, ErrPaginationLoop) {
		t.Fatalf("expected loop error, got %v", err)
	}
	// 超过最大页数
	_, err = Paginate(context.Background(), 2, func(ctx context.Context, token string) ([]int, string, error) {
		return []int{1}, token + "x", nil
	})
	if err == nil {
		t.Fatal("expected max pages error")
	}
	// 抓取错误
	sentinel := errors.New("fetch failed")
	out, err := Paginate(context.Background(), 10, func(ctx context.Context, token string) ([]int, string, error) {
		return []int{1}, "", sentinel
	})
	if !errors.Is(err, sentinel) || len(out) != 0 {
		t.Fatalf("expected sentinel error, got out=%v err=%v", out, err)
	}
	// ctx 取消
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := Paginate(ctx, 10, func(context.Context, string) ([]int, string, error) {
		t.Fatal("should not fetch when ctx canceled")
		return nil, "", nil
	}); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected canceled, got %v", err)
	}
	// maxPages 默认值
	out, err = Paginate[int](context.Background(), 0, func(ctx context.Context, token string) ([]int, string, error) {
		return nil, "", nil
	})
	if err != nil || len(out) != 0 {
		t.Fatalf("empty paginate: out=%v err=%v", out, err)
	}
}
