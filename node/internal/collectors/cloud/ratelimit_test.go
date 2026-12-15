package cloud

import (
	"context"
	"errors"
	"sync"
	"testing"
	"time"
)

type fakeClock struct {
	mu    sync.Mutex
	now   time.Time
	slept []time.Duration
}

func (c *fakeClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *fakeClock) Sleep(ctx context.Context, d time.Duration) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.slept = append(c.slept, d)
	c.now = c.now.Add(d)
	return ctx.Err()
}

func TestRateLimiterBurstAndRefill(t *testing.T) {
	clk := &fakeClock{now: time.Unix(1000, 0)}
	rl := NewRateLimiter(RateSpec{QPS: 2, Burst: 1}, LimiterFactory{Now: clk.Now, Sleep: clk.Sleep})
	ctx := context.Background()
	if err := rl.Wait(ctx); err != nil {
		t.Fatal(err)
	}
	if err := rl.Wait(ctx); err != nil {
		t.Fatal(err)
	}
	if len(clk.slept) != 1 || clk.slept[0] != 500*time.Millisecond {
		t.Fatalf("expected one 500ms wait, got %v", clk.slept)
	}
	if err := rl.Wait(ctx); err != nil {
		t.Fatal(err)
	}
	if len(clk.slept) != 2 || clk.slept[1] != 500*time.Millisecond {
		t.Fatalf("expected second 500ms wait, got %v", clk.slept)
	}
}

func TestRateLimiterBurstAllowsBurst(t *testing.T) {
	clk := &fakeClock{now: time.Unix(1000, 0)}
	rl := NewRateLimiter(RateSpec{QPS: 1, Burst: 3}, LimiterFactory{Now: clk.Now, Sleep: clk.Sleep})
	for i := 0; i < 3; i++ {
		if err := rl.Wait(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if len(clk.slept) != 0 {
		t.Fatalf("burst should not wait, got %v", clk.slept)
	}
}

func TestRateLimiterDefaultsAndContextCancel(t *testing.T) {
	clk := &fakeClock{now: time.Unix(1000, 0)}
	rl := NewRateLimiter(RateSpec{}, LimiterFactory{Now: clk.Now, Sleep: clk.Sleep})
	if err := rl.Wait(context.Background()); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := rl.Wait(ctx); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected context canceled, got %v", err)
	}

	ctx2, cancel2 := context.WithCancel(context.Background())
	rl2 := NewRateLimiter(RateSpec{QPS: 1, Burst: 1}, LimiterFactory{
		Now: func() time.Time { return time.Unix(0, 0) },
		Sleep: func(ctx context.Context, d time.Duration) error {
			cancel2()
			return ctx.Err()
		},
	})
	if err := rl2.Wait(ctx2); err != nil {
		t.Fatal(err)
	}
	if err := rl2.Wait(ctx2); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected canceled during sleep, got %v", err)
	}
}

func TestLimiterSetWaitAndSpecs(t *testing.T) {
	clk := &fakeClock{now: time.Unix(1000, 0)}
	specs := map[string]RateSpec{
		"api.a": {QPS: 1, Burst: 1, Documented: true, Source: "doc"},
	}
	set := NewLimiterSet(specs, LimiterFactory{Now: clk.Now, Sleep: clk.Sleep})
	if err := set.Wait(context.Background(), "api.a"); err != nil {
		t.Fatal(err)
	}
	if err := set.Wait(context.Background(), "api.a"); err != nil {
		t.Fatal(err)
	}
	if len(clk.slept) != 1 || clk.slept[0] != time.Second {
		t.Fatalf("unexpected waits %v", clk.slept)
	}
	if spec, ok := set.Spec("api.a"); !ok || !spec.Documented {
		t.Fatalf("spec not found: %+v", spec)
	}
	if _, ok := set.Spec("missing"); ok {
		t.Fatal("unexpected spec")
	}
	if err := set.Wait(context.Background(), "missing"); err == nil {
		t.Fatal("expected error for unregistered api")
	}
	all := set.Specs()
	all["api.a"] = RateSpec{QPS: 99}
	if spec, _ := set.Spec("api.a"); spec.QPS != 1 {
		t.Fatal("Specs should return a copy")
	}
	// 并发访问限流器集合，配合 -race 检查。
	var wg sync.WaitGroup
	for i := 0; i < 5; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			_ = set.Wait(context.Background(), "api.a")
		}()
	}
	wg.Wait()
}

func TestSleepContext(t *testing.T) {
	if err := sleepContext(context.Background(), 0); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := sleepContext(ctx, time.Hour); !errors.Is(err, context.Canceled) {
		t.Fatalf("expected canceled, got %v", err)
	}
	if err := sleepContext(context.Background(), time.Millisecond); err != nil {
		t.Fatal(err)
	}
}
