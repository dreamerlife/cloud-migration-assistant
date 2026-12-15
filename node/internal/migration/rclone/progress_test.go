package rclone

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func TestParseLogLineAndStats(t *testing.T) {
	line := `{"time":"2026-12-15T15:09:13Z","level":"info","msg":"stats","object":"a.txt","stats":{"bytes":3,"totalBytes":6,"checks":1,"totalChecks":2,"transfers":1,"totalTransfers":2,"errors":0,"elapsedTime":1.25,"eta":null,"speed":12.5,"fatalError":false,"retryError":false,"listed":4}}`
	l, err := ParseLogLine([]byte(line))
	if err != nil {
		t.Fatal(err)
	}
	if l.Level != "info" || l.Object != "a.txt" || l.Stats == nil {
		t.Fatalf("unexpected line: %+v", l)
	}
	s := *l.Stats
	if s.Bytes != 3 || s.TotalBytes != 6 || s.Percent() != 50 {
		t.Fatalf("stats mismatch: %+v percent=%v", s, s.Percent())
	}
	if s.Elapsed() != 1250*time.Millisecond {
		t.Fatalf("elapsed = %v", s.Elapsed())
	}
	if s.ETA != nil {
		t.Fatalf("eta should be nil for null: %v", *s.ETA)
	}
	if _, err := ParseLogLine([]byte("not json")); err == nil {
		t.Fatal("expected error")
	}
}

func TestSecondsUnmarshal(t *testing.T) {
	var v struct {
		A Seconds  `json:"a"`
		B Seconds  `json:"b"`
		C Seconds  `json:"c"`
		D *Seconds `json:"d"`
		N Seconds  `json:"n"`
	}
	data := `{"a":1.5,"b":"2.25","c":"3s","d":null,"n":null}`
	if err := json.Unmarshal([]byte(data), &v); err != nil {
		t.Fatal(err)
	}
	if v.A != 1.5 || v.B != 2.25 || v.C != 3 {
		t.Fatalf("unexpected seconds: %+v", v)
	}
	if v.D != nil || v.N != 0 {
		t.Fatalf("nullable: d=%v n=%v", v.D, v.N)
	}
	var e struct {
		X Seconds `json:"x"`
	}
	if err := json.Unmarshal([]byte(`{"x":"abc"}`), &e); err == nil {
		t.Fatal("expected duration parse error")
	}
	if err := json.Unmarshal([]byte(`{"x":""}`), &e); err != nil || e.X != 0 {
		t.Fatalf("empty string: %v %v", e.X, err)
	}
	if err := json.Unmarshal([]byte(`{"x":{"a":1}}`), &e); err == nil {
		t.Fatal("expected type error")
	}
}

func TestProgressTrackerFeed(t *testing.T) {
	logs := strings.Join([]string{
		`{"level":"notice","msg":"config not found"}`,
		`not-json-line`,
		`{"level":"error","msg":"failed copy","object":"a.txt"}`,
		`{"level":"warning","msg":"warn"}`,
		`{"level":"info","msg":"stats1","stats":{"bytes":10,"totalBytes":20,"errors":0,"elapsedTime":1,"eta":2.5,"speed":5}}`,
		`{"level":"info","msg":"stats2","stats":{"bytes":20,"totalBytes":20,"errors":1,"elapsedTime":2,"eta":0,"speed":10}}`,
	}, "\n")
	p := NewProgressTracker()
	var callbacks []Stats
	p.OnStats = func(s Stats) { callbacks = append(callbacks, s) }
	if err := p.Feed(strings.NewReader(logs)); err != nil {
		t.Fatal(err)
	}
	if p.Lines != 6 || p.Skipped != 1 {
		t.Fatalf("lines=%d skipped=%d", p.Lines, p.Skipped)
	}
	if p.Latest.Bytes != 20 || p.Latest.Errors != 1 || p.Latest.Percent() != 100 {
		t.Fatalf("latest = %+v", p.Latest)
	}
	if len(callbacks) != 2 {
		t.Fatalf("callbacks = %d", len(callbacks))
	}
	msgs := p.ErrorMessages()
	if len(msgs) != 2 || !strings.Contains(msgs[0], "a.txt") || !strings.Contains(msgs[1], "warning") {
		t.Fatalf("messages = %v", msgs)
	}
	if err := p.FeedBytes([]byte("")); err != nil {
		t.Fatal(err)
	}
}

func TestProgressTrackerFeedError(t *testing.T) {
	// 超长行触发 Scanner 错误
	long := strings.Repeat("x", 5*1024*1024)
	if err := NewProgressTracker().Feed(strings.NewReader(long)); err == nil {
		t.Fatal("expected scanner error for long line")
	}
}

func TestPercentAndFormatStats(t *testing.T) {
	if (Stats{}).Percent() != 0 {
		t.Fatal("zero total should be 0")
	}
	if (Stats{Bytes: 200, TotalBytes: 100}).Percent() != 100 {
		t.Fatal("percent should cap at 100")
	}
	if (Stats{Bytes: -1, TotalBytes: 100}).Percent() != 0 {
		t.Fatal("percent should floor at 0")
	}
	eta := Seconds(3.5)
	s := Stats{Bytes: 5, TotalBytes: 10, Transfers: 1, TotalTransfers: 2, Errors: 0, Speed: 1234, ETA: &eta}
	out := FormatStats(s)
	for _, want := range []string{"bytes=5/10", "50.0%", "transfers=1/2", "errors=0", "speed=1234B/s", "eta=3.5s"} {
		if !strings.Contains(out, want) {
			t.Errorf("FormatStats = %q, missing %q", out, want)
		}
	}
	s2 := Stats{Bytes: 5, TotalBytes: 10}
	if strings.Contains(FormatStats(s2), "speed=") || strings.Contains(FormatStats(s2), "eta=") {
		t.Fatalf("no speed/eta expected: %s", FormatStats(s2))
	}
}
