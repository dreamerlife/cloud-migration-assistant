// Package rclone 封装 rclone 命令行与 rclone rc 远程控制接口，用于对象存储与文件迁移
// （PRD 3.10、ST-06）。
//
// 本包不直接依赖具体进程：命令执行通过 CommandRunner 注入，rclone rc 通过 HTTPDoer
// 注入，便于单元测试。包内包含：
//   - Options：rclone copy/sync 参数构造（--metadata、--links、--create-empty-src-dirs、
//     --s3-storage-class、分片阈值等，见 options.go）；
//   - RemoteConfig：local / s3 / sftp / smb / NFS 挂载点的 rclone 配置生成（remote.go）；
//   - Runner：外部 rclone 进程封装（runner.go）；
//   - RCClient：rclone rcd 的 JSON-RPC over HTTP 客户端（rc.go）；
//   - ProgressTracker / ParseLogLine：解析 rclone --use-json-log 日志与进度（progress.go）；
//   - AttributeSyncer / BuildFileFixCommands / BuildObjectMetadataFixRequest：
//     rclone 之后属性同步补齐步骤的入口（attributes.go，见 ADR-12）。
package rclone
