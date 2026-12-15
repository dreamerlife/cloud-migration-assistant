package cloud

import "time"

// CommonTimeLayouts 常用时间格式，供子包解析各云返回时间。
var CommonTimeLayouts = []string{
	"2006-01-02T15:04:05.999999999Z07:00",
	"2006-01-02T15:04:05Z07:00",
	"2006-01-02T15:04:05Z",
	"2006-01-02T15:04:05.000Z",
	"2006-01-02T15:04:05.000000",
	"2006-01-02T15:04:05",
	"2006-01-02 15:04:05",
	"2006-01-02T15:04Z",
	"2006-01-02T15:04:05+08:00",
}

// ParseCommonTime 使用 CommonTimeLayouts 解析时间，失败返回零值。
func ParseCommonTime(s string) time.Time {
	return ParseTime(CommonTimeLayouts, s)
}

// DerefString 解引用字符串指针，nil 返回空串。
func DerefString(p *string) string {
	if p == nil {
		return ""
	}
	return *p
}

// DerefInt32 解引用 int32 指针，nil 返回 0。
func DerefInt32(p *int32) int32 {
	if p == nil {
		return 0
	}
	return *p
}

// DerefInt64 解引用 int64 指针，nil 返回 0。
func DerefInt64(p *int64) int64 {
	if p == nil {
		return 0
	}
	return *p
}

// DerefBool 解引用 bool 指针，nil 返回 false。
func DerefBool(p *bool) bool {
	if p == nil {
		return false
	}
	return *p
}

// DerefUint64 解引用 uint64 指针，nil 返回 0。
func DerefUint64(p *uint64) uint64 {
	if p == nil {
		return 0
	}
	return *p
}
