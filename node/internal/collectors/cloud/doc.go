// Package cloud 提供云平台只读 API 采集的公共能力（PRD D-02）：统一资源与监控模型、
// Provider 接口、能力声明、凭据环境变量读取、限流、重试、分页、错误映射与脱敏日志。
//
// 四家云（阿里云、华为云、腾讯云、天翼云）的适配实现位于子包 aliyun、huawei、tencent、ctyun。
// 技术验证结论、接口清单、权限策略与限流值见 docs/adr/ADR-13-四云API数据可得性.md。
package cloud
