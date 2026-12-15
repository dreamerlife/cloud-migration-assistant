#!/bin/sh
# T0-07 资源采集脚本（POSIX sh，读取 /proc/<pid>/stat 与 /proc/<pid>/status）：
# 统计指定进程的 CPU%（100% = 1 核）与 RSS（MB = 1024 KiB）。
# 在 Linux 容器内运行（读取容器内 /proc），不依赖 awk/python，仅需 sh、sleep。
set -eu

PID=""
INTERVAL=1
DURATION=60
OUT=""
LABEL=""
SERIES=0

usage() {
	cat <<'USAGE'
usage: sample-resources.sh --pid PID [--interval SEC] [--duration SEC] [--out FILE] [--label LABEL] [--series]
  --pid      被采样进程 PID（读取 /proc/PID/stat 与 /proc/PID/status）
  --interval 采样间隔秒，默认 1
  --duration 采样时长秒，默认 60
  --out      输出 JSON 路径；缺省打印到标准输出
  --label    写入 JSON 的标签（如系统镜像名）
  --series   在 JSON 中附带逐样本序列
USAGE
}

while [ "$#" -gt 0 ]; do
	case "$1" in
	--pid) PID="$2"; shift 2 ;;
	--interval) INTERVAL="$2"; shift 2 ;;
	--duration) DURATION="$2"; shift 2 ;;
	--out) OUT="$2"; shift 2 ;;
	--label) LABEL="$2"; shift 2 ;;
	--series) SERIES=1; shift ;;
	-h|--help) usage; exit 0 ;;
	*) echo "unknown argument: $1" >&2; usage >&2; exit 2 ;;
	esac
done

case "$PID" in ''|*[!0-9]*) echo "--pid must be a numeric PID" >&2; exit 2 ;; esac
case "$INTERVAL" in ''|*[!0-9]*) echo "--interval must be an integer >= 1" >&2; exit 2 ;; esac
case "$DURATION" in ''|*[!0-9]*) echo "--duration must be an integer >= 1" >&2; exit 2 ;; esac
[ "$INTERVAL" -ge 1 ] || { echo "--interval must be >= 1" >&2; exit 2; }
[ "$DURATION" -ge 1 ] || { echo "--duration must be >= 1" >&2; exit 2; }

[ -r "/proc/$PID/stat" ] || { echo "cannot read /proc/$PID/stat" >&2; exit 1; }

CLK_TCK=$(getconf CLK_TCK 2>/dev/null || echo 100)
case "$CLK_TCK" in ''|*[!0-9]*) CLK_TCK=100 ;; esac
[ "$CLK_TCK" -ge 1 ] || CLK_TCK=100

# 当前时间（自启动起，单位 1/100 秒），来自 /proc/uptime，避免依赖 date。
now_cs() {
	read -r up _ < /proc/uptime
	sec=${up%%.*}
	frac=${up#*.}
	[ "$frac" = "$up" ] && frac="00"
	frac="${frac}00"
	frac=${frac%"${frac#??}"}
	case "$frac" in
	0*) frac=${frac#0} ;;
	esac
	[ -n "$frac" ] || frac=0
	echo $((sec * 100 + frac))
}

# 读取 /proc/PID/stat 的 utime+stime（时钟滴答），结果写入全局变量 STAT_TICKS。
read_stat() {
	IFS= read -r stat_line < "/proc/$PID/stat" || return 1
	rest=${stat_line##*) }
	# 去掉前缀后 ${1}=state(第3列)，utime=第14列=${12}，stime=第15列=${13}。
	# shellcheck disable=SC2086  # 需要按空格拆分为位置参数
	set -- $rest
	[ "$#" -ge 15 ] || return 1
	STAT_TICKS=$(( ${12} + ${13} ))
	return 0
}

# 读取 /proc/PID/status 的 VmRSS（kB），结果写入全局变量 STAT_RSS_KB。
read_status_rss() {
	STAT_RSS_KB=0
	while read -r key val _unit; do
		if [ "$key" = "VmRSS:" ]; then
			STAT_RSS_KB=$val
			break
		fi
	done < "/proc/$PID/status"
	case "$STAT_RSS_KB" in ''|*[!0-9]*) STAT_RSS_KB=0 ;; esac
}

fmt2() {
	# 将 x100 缩放整数格式化为 "整数.两位小数"
	v=$1
	printf '%d.%02d' "$((v / 100))" "$((v % 100))"
}

read_stat || { echo "failed to parse /proc/$PID/stat" >&2; exit 1; }
read_status_rss
start_cs=$(now_cs)
prev_cs=$start_cs
prev_ticks=$STAT_TICKS
first_ticks=$STAT_TICKS
total_dticks=0
total_dcs=0
sample_count=0
cpu_max_x100=0
rss_peak_kb=$STAT_RSS_KB
rss_sum_kb=$STAT_RSS_KB
rss_avg_count=1
series=""

while :; do
	sleep "$INTERVAL"
	now=$(now_cs)
	elapsed_cs=$((now - start_cs))
	if read_stat; then
		read_status_rss
		dcs=$((now - prev_cs))
		dticks=$((STAT_TICKS - prev_ticks))
		[ "$dcs" -gt 0 ] || dcs=1
		[ "$dticks" -ge 0 ] || dticks=0
		# 区间 CPU% × 100 = dticks * 1000000 / (clk * dcs)
		cpu_x100=$((dticks * 1000000 / (CLK_TCK * dcs)))
		total_dticks=$((total_dticks + dticks))
		total_dcs=$((total_dcs + dcs))
		[ "$cpu_x100" -gt "$cpu_max_x100" ] && cpu_max_x100=$cpu_x100
		sample_count=$((sample_count + 1))
		rss_sum_kb=$((rss_sum_kb + STAT_RSS_KB))
		rss_avg_count=$((rss_avg_count + 1))
		if [ "$STAT_RSS_KB" -gt "$rss_peak_kb" ]; then rss_peak_kb=$STAT_RSS_KB; fi
		if [ "$SERIES" -eq 1 ]; then
			t_s=$(fmt2 "$elapsed_cs")
			cpu_s=$(fmt2 "$cpu_x100")
			rss_mb_x100=$((STAT_RSS_KB * 100 / 1024))
			rss_s=$(fmt2 "$rss_mb_x100")
			series="${series}${series:+,}{\"t_s\":${t_s},\"cpu_percent\":${cpu_s},\"rss_mb\":${rss_s}}"
		fi
		prev_cs=$now
		prev_ticks=$STAT_TICKS
	else
		echo "process $PID disappeared during sampling" >&2
		exit 1
	fi
	if [ "$elapsed_cs" -ge $((DURATION * 100)) ]; then
		break
	fi
done

elapsed_total_cs=$((prev_cs - start_cs))
total_dticks=$((prev_ticks - first_ticks))
[ "$elapsed_total_cs" -gt 0 ] || elapsed_total_cs=1
avg_cpu_x100=$((total_dticks * 1000000 / (CLK_TCK * elapsed_total_cs)))
[ "$sample_count" -gt 0 ] || sample_count=1
rss_avg_kb=$((rss_sum_kb / rss_avg_count))
rss_avg_x100=$((rss_avg_kb * 100 / 1024))
rss_peak_x100=$((rss_peak_kb * 100 / 1024))
elapsed_s2=$(fmt2 "$elapsed_total_cs")
avg_cpu=$(fmt2 "$avg_cpu_x100")
max_cpu=$(fmt2 "$cpu_max_x100")
avg_rss=$(fmt2 "$rss_avg_x100")
peak_rss=$(fmt2 "$rss_peak_x100")

json=$(
	cat <<JSON
{
  "label": "${LABEL}",
  "pid": ${PID},
  "interval_s": ${INTERVAL},
  "duration_s": ${DURATION},
  "elapsed_s": ${elapsed_s2},
  "samples": ${sample_count},
  "clock_ticks_per_second": ${CLK_TCK},
  "cpu_definition": "CPU% relative to one core (100% = 1 core = container --cpus=1 quota); from /proc/<pid>/stat utime+stime deltas",
  "cpu_percent_avg": ${avg_cpu},
  "cpu_percent_max": ${max_cpu},
  "rss_avg_mb": ${avg_rss},
  "rss_peak_mb": ${peak_rss},
  "rss_peak_kb": ${rss_peak_kb}${series:+,}
JSON
)
if [ "$SERIES" -eq 1 ]; then
	json="${json}
  \"series\": [${series}]
}"
else
	# 移除上一行末尾多余逗号并补右花括号。
	json="${json%
}
}"
fi

if [ -n "$OUT" ]; then
	printf '%s\n' "$json" > "$OUT"
else
	printf '%s\n' "$json"
fi
