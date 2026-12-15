package cloud

import (
	"context"
	"errors"
	"fmt"
)

// PageFetcher 获取一页数据，并返回下一页游标（空串表示结束）。
type PageFetcher[T any] func(ctx context.Context, token string) (items []T, next string, err error)

// ErrPaginationLoop 检测到分页游标重复，防止死循环。
var ErrPaginationLoop = errors.New("cloud pagination: repeated page token")

// Paginate 顺序拉取全部分页，maxPages <= 0 时默认最多 1000 页。
func Paginate[T any](ctx context.Context, maxPages int, fetch PageFetcher[T]) ([]T, error) {
	if maxPages <= 0 {
		maxPages = 1000
	}
	var all []T
	token := ""
	seen := map[string]struct{}{}
	for page := 0; page < maxPages; page++ {
		if err := ctx.Err(); err != nil {
			return all, err
		}
		items, next, err := fetch(ctx, token)
		if err != nil {
			return all, err
		}
		all = append(all, items...)
		if next == "" {
			return all, nil
		}
		if _, dup := seen[next]; dup {
			return all, fmt.Errorf("%w: %q", ErrPaginationLoop, next)
		}
		seen[next] = struct{}{}
		token = next
	}
	return all, fmt.Errorf("cloud pagination: exceeded max pages %d", maxPages)
}
