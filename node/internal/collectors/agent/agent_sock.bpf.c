//go:build ignore

/*
 * T0-07 / ADR-10 Agent 短连接采集 eBPF 程序（CO-RE）。
 *
 * 挂载点：raw_tracepoint/inet_sock_set_state（内核 4.16+ 提供）。
 * 只上报 TCP 新进入 ESTABLISHED 的连接（主动 connect 与被动 accept 均会经过该状态），
 * 作为 1 秒 /proc/net + sock_diag 轮询的补充，用于捕获生命周期小于 1 秒的短连接。
 *
 * 编译方式见 deploy/test/t0-07/build-ebpf.sh（clang -target bpf，产出 agent_sock.o）。
 * 结构体使用 preserve_access_index，由 clang 生成 BTF 与 CO-RE 重定位，
 * 加载时由 cilium/ebpf 按目标内核 /sys/kernel/btf/vmlinux 解析字段偏移。
 */

#define SEC(name) __attribute__((section(name), used))
#define __uint(name, val) int (*name)[val]
#define __type(name, val) typeof(val) *name
#define __always_inline inline __attribute__((always_inline))

typedef unsigned char __u8;
typedef unsigned short __u16;
typedef unsigned int __u32;
typedef unsigned long long __u64;
typedef unsigned int __be32;
typedef unsigned short __be16;

#define BPF_MAP_TYPE_PERF_EVENT_ARRAY 4
#define BPF_F_CURRENT_CPU 0xffffffffULL
#define TCP_ESTABLISHED 1
#define AF_INET 2
#define AF_INET6 10
#define IPPROTO_TCP 6

static long (*bpf_probe_read)(void *dst, __u32 size, const void *unsafe_ptr) = (void *) 4;
static long (*bpf_perf_event_output)(void *ctx, void *map, __u64 flags, void *data, __u64 size) = (void *) 25;
static __u64 (*bpf_get_current_pid_tgid)(void) = (void *) 14;

char LICENSE[] SEC("license") = "GPL";

/* 与 userspace ebpf_decode.go 中 eventLayout 保持一致的固定布局（60 字节）。 */
struct event_t {
	__u32 family;
	__u16 sport;    /* host byte order (skc_num) */
	__u16 dport;    /* host byte order (bswap16(skc_dport)) */
	__u32 oldstate;
	__u32 newstate;
	__u32 pid;      /* thread id (low 32 of bpf_get_current_pid_tgid) */
	__u32 tgid;     /* process id (high 32) */
	__u32 pad;
	__u8 saddr[16]; /* IPv4: 前 4 字节；IPv6: 16 字节，均为网络字节序 */
	__u8 daddr[16];
};

struct {
	__uint(type, BPF_MAP_TYPE_PERF_EVENT_ARRAY);
	__uint(key_size, sizeof(__u32));
	__uint(value_size, sizeof(__u32));
} events SEC(".maps");

/* 最小化内核结构定义：仅用于 CO-RE 字段名匹配，不依赖内核头文件。 */
struct in6_addr {
	__u8 s6_addr[16];
};

struct sock_common {
	union {
		struct {
			__be32 skc_daddr;
			__be32 skc_rcv_saddr;
		};
	};
	union {
		unsigned int skc_hash;
		__u16 skc_u16hashes[2];
	};
	union {
		struct {
			__be16 skc_dport;
			__u16 skc_num;
		};
	};
	unsigned short skc_family;
	volatile unsigned char skc_state;
	struct in6_addr skc_v6_daddr;
	struct in6_addr skc_v6_rcv_saddr;
} __attribute__((preserve_access_index));

struct sock {
	struct sock_common __sk_common;
	__u16 sk_protocol;
} __attribute__((preserve_access_index));

struct raw_tp_args {
	__u64 args[4];
};

#define CORE_READ(dst, src, field) \
	bpf_probe_read((void *)(dst), sizeof(*(dst)), \
		       (const void *)__builtin_preserve_access_index(&(src)->field))

static __always_inline int process_sock(void *ctx, struct sock *sk, __u32 oldstate, __u32 newstate) {
	if (newstate != TCP_ESTABLISHED)
		return 0;
	if (sk == 0)
		return 0;

	__u16 family = 0, sport = 0, dport_be = 0, proto = 0;
	if (CORE_READ(&family, sk, __sk_common.skc_family) != 0)
		return 0;
	if (family != AF_INET && family != AF_INET6)
		return 0;
	if (CORE_READ(&proto, sk, sk_protocol) != 0)
		return 0;
	if (proto != IPPROTO_TCP)
		return 0;
	if (CORE_READ(&sport, sk, __sk_common.skc_num) != 0)
		return 0;
	if (CORE_READ(&dport_be, sk, __sk_common.skc_dport) != 0)
		return 0;

	struct event_t e = {};
	e.family = family;
	e.sport = sport;
	e.dport = __builtin_bswap16(dport_be);
	e.oldstate = oldstate;
	e.newstate = newstate;

	__u64 pid_tgid = bpf_get_current_pid_tgid();
	e.pid = (__u32)pid_tgid;
	e.tgid = (__u32)(pid_tgid >> 32);

	if (family == AF_INET) {
		__be32 s4 = 0, d4 = 0;
		if (CORE_READ(&s4, sk, __sk_common.skc_rcv_saddr) != 0)
			return 0;
		if (CORE_READ(&d4, sk, __sk_common.skc_daddr) != 0)
			return 0;
		__builtin_memcpy(&e.saddr[0], &s4, 4);
		__builtin_memcpy(&e.daddr[0], &d4, 4);
	} else {
		struct in6_addr s6 = {}, d6 = {};
		if (CORE_READ(&s6, sk, __sk_common.skc_v6_rcv_saddr) != 0)
			return 0;
		if (CORE_READ(&d6, sk, __sk_common.skc_v6_daddr) != 0)
			return 0;
		__builtin_memcpy(e.saddr, &s6, 16);
		__builtin_memcpy(e.daddr, &d6, 16);
	}

	bpf_perf_event_output(ctx, &events, BPF_F_CURRENT_CPU, &e, sizeof(e));
	return 0;
}

/*
 * 不同内核版本的 tracepoint TP_PROTO 参数个数不同：
 *  - 旧内核：inet_sock_set_state(sk, other, oldstate, newstate) —— 4 个参数；
 *  - 新内核（6.10 已确认）：inet_sock_set_state(sk, oldstate, newstate) —— 3 个参数。
 * 加载器先尝试挂载 4 参数版本（4 参数内核对 3 参数程序也会接受，导致读错参数），
 * 若挂载被内核拒绝（EINVAL，ctx 访问超出 nr_args），再回退挂载 3 参数版本。
 */
SEC("raw_tracepoint/inet_sock_set_state_4args")
int handle_inet_sock_set_state_4(void *ctx) {
	struct raw_tp_args *a = (struct raw_tp_args *)ctx;
	return process_sock(ctx, (struct sock *)a->args[0], (__u32)a->args[2], (__u32)a->args[3]);
}

SEC("raw_tracepoint/inet_sock_set_state_3args")
int handle_inet_sock_set_state_3(void *ctx) {
	struct raw_tp_args *a = (struct raw_tp_args *)ctx;
	return process_sock(ctx, (struct sock *)a->args[0], (__u32)a->args[1], (__u32)a->args[2]);
}
