package cloud

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"time"
)

// RateSpec 单个接口的限流配置，值来自各云官方文档（查询日期 2026-12-15）。
type RateSpec struct {
	// QPS 每秒允许的请求数；由“每周期次数 / 周期秒数”换算。
	QPS float64
	// Burst 允许的突发请求数；小于 1 时按 1 处理。
	Burst int
	// Documented 是否来自官方文档明确标注的限流值；false 表示文档未公布、采用保守默认值。
	Documented bool
	// Source 文档出处链接。
	Source string
	// Note 限流口径说明（例如腾讯云为 API + 地域 + 子账号）。
	Note string
}

// LimiterFactory 创建限流器，便于测试替换时钟/等待实现。
type LimiterFactory struct {
	Now   func() time.Time
	Sleep func(ctx context.Context, d time.Duration) error
}

// RateLimiter 令牌桶限流器（并发安全）。
type RateLimiter struct {
	qps   float64
	burst float64

	mu     sync.Mutex
	tokens float64
	last   time.Time
	now    func() time.Time
	sleep  func(ctx context.Context, d time.Duration) error
}

// NewRateLimiter 根据 RateSpec 创建令牌桶限流器。
func NewRateLimiter(spec RateSpec, hooks LimiterFactory) *RateLimiter {
	qps := spec.QPS
	if qps <= 0 {
		qps = 1
	}
	burst := spec.Burst
	if burst < 1 {
		burst = 1
	}
	now := hooks.Now
	if now == nil {
		now = time.Now
	}
	sleep := hooks.Sleep
	if sleep == nil {
		sleep = sleepContext
	}
	return &RateLimiter{
		qps:    qps,
		burst:  float64(burst),
		tokens: float64(burst),
		last:   now(),
		now:    now,
		sleep:  sleep,
	}
}

// Spec 中的文档信息仅用于说明；QPS 必须大于 0。
func (r *RateLimiter) Wait(ctx context.Context) error {
	for {
		if err := ctx.Err(); err != nil {
			return err
		}
		r.mu.Lock()
		now := r.now()
		elapsed := now.Sub(r.last).Seconds()
		if elapsed > 0 {
			r.tokens += elapsed * r.qps
			if r.tokens > r.burst {
				r.tokens = r.burst
			}
			r.last = now
		}
		if r.tokens >= 1 {
			r.tokens--
			r.mu.Unlock()
			return nil
		}
		need := (1 - r.tokens) / r.qps
		r.mu.Unlock()
		if err := r.sleep(ctx, time.Duration(need*float64(time.Second))); err != nil {
			return err
		}
	}
}

func sleepContext(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return nil
	}
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}

// LimiterSet 按接口名管理限流器；未注册的接口返回错误，避免无意绕过限流。
type LimiterSet struct {
	mu       sync.Mutex
	specs    map[string]RateSpec
	limiters map[string]*RateLimiter
	hooks    LimiterFactory
}

// NewLimiterSet 创建接口限流集合。
func NewLimiterSet(specs map[string]RateSpec, hooks LimiterFactory) *LimiterSet {
	cp := make(map[string]RateSpec, len(specs))
	for k, v := range specs {
		cp[k] = v
	}
	return &LimiterSet{
		specs:    cp,
		limiters: make(map[string]*RateLimiter, len(cp)),
		hooks:    hooks,
	}
}

// Wait 等待指定接口的限流令牌。
func (s *LimiterSet) Wait(ctx context.Context, api string) error {
	s.mu.Lock()
	lim, ok := s.limiters[api]
	if !ok {
		spec, exists := s.specs[api]
		if !exists {
			s.mu.Unlock()
			return fmt.Errorf("rate limit not registered for API %q", api)
		}
		lim = NewRateLimiter(spec, s.hooks)
		s.limiters[api] = lim
	}
	s.mu.Unlock()
	return lim.Wait(ctx)
}

// Spec 返回接口的限流配置。
func (s *LimiterSet) Spec(api string) (RateSpec, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	spec, ok := s.specs[api]
	return spec, ok
}

// Specs 返回所有限流配置的副本。
func (s *LimiterSet) Specs() map[string]RateSpec {
	out := make(map[string]RateSpec, len(s.specs))
	for k, v := range s.specs {
		out[k] = v
	}
	return out
}

// ErrRateLimitNotRegistered 当接口未登记限流配置时返回。
var ErrRateLimitNotRegistered = errors.New("rate limit not registered")
