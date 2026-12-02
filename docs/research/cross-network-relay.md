# 手机跨网访问与公网中继调研

2026-11-27 核对。场景是 Mac 留在家里，手机拔掉 USB，改走蜂窝或异地 Wi-Fi，仍能读取获授权的最新用量或 Codex 会话。依据是公开文档、固定版本源码与 Magpie 已有验收记录。[Paseo v0.17.6](https://github.com/getpaseo/paseo/releases/tag/v0.17.6) · [T3 Code v0.1.13](https://github.com/pingdotgg/t3code/releases/tag/v0.1.13)

## 对 Magpie 的建议

**把项目运营的公网中继作为普通用户的跨网入口。** 两端主动向公网发起连接，用户在 Mac 开启远程访问、在手机扫码即可建立授权。家用路由器无需端口转发，两边都需要能访问公网入口。如果两端已通过 Tailscale 等私网互通，也可以连接私网地址。Mac 及伴随服务需要在线，实时结果仍取自 Mac 上的网关或会话服务。

首轮公网内测沿用已有的 Paseo v2 `protected` 通道和 Magpie 的设备授权，接入项目自托管的 Paseo Relay。家中同网可以继续用已有的 HTTPS 网关直查用量。家庭 Wi-Fi 下扫码直连伴随服务是另一项能力，建议参考 T3 Code 的同主机多路线设计。[Mac 插件与本地复现](../../magpie-plugin/README.md) · [局域网用量契约](../usage/README.md)

## Paseo 与 T3 Code 怎么做

| 对比项 | Paseo | T3 Code |
| --- | --- | --- |
| 手机跨网访问 | 新安装默认关闭中继。启用后，电脑出站连接中继，手机扫码从中继连到电脑，无需自备 VPN。可从手机直接添加同一主机的 Tailscale 路线。[连接说明](https://paseo.sh/docs/connectivity.md) | 开启 T3 Connect，Mac 的 `cloudflared` 建立出站隧道，手机登录同一账号选主机。账号关联、隧道分配和首次授权由 Relay Worker 协调，日常 HTTP 和 WebSocket 走该主机的 Cloudflare 隧道。[远程访问](https://github.com/pingdotgg/t3code/blob/v0.1.13/docs/user/remote-access.md#L3-L26) · [T3 Connect 架构](https://github.com/pingdotgg/t3code/blob/v0.1.13/docs/internals/06_t3-connect.md#L1-L21) |
| 加密和授权 | 手机从配对信息取得主机公钥，`protected` 使用 Noise 建立端到端加密。中继可见连接 IP、标识和时序等元数据。Paseo 可选主机口令，Magpie 在同类加密通道中单独检查设备签名与权限。[官方安全模型](https://paseo.sh/docs/security.md) · [Magpie 配对协议](../../magpie-plugin/README.md) | 隧道路径使用 HTTPS，首次凭据绑定手机密钥，可开启新设备审批。维护者说明完整端到端加密尚待实现，本次在 v0.1.13 确认的是隧道传输与设备认证。[授权设计](https://github.com/pingdotgg/t3code/blob/v0.1.13/docs/internals/06_t3-connect.md#L16-L37) · [维护者说明](https://github.com/pingdotgg/t3code/issues/32098#issuecomment-6869049926) |
| 同网和切网 | 给同一台主机添加多个连接后，客户端会按可用性和探测延迟选路。[选路源码](https://github.com/getpaseo/paseo/blob/v0.17.6/packages/app/src/utils/connection-selection.ts#L26-L49) | 支持独立 LAN 扫码和 Tailscale HTTPS。环境身份独立于 IP 和域名，客户端可学习 LAN 路线，按优先级选路、超时回退，并恢复高优先级路线。[多路线说明](https://github.com/pingdotgg/t3code/blob/v0.1.13/docs/user/remote-access.md#L21-L37) · [主机身份设计](https://github.com/pingdotgg/t3code/blob/v0.1.13/docs/internals/05_remote.md#L7-L18) |
| 自托管 | 官方生产中继是独立的 Elixir 服务，公开发布通用容器，并提供 `/health`、`/ready` 和连接指标。[生产架构](https://github.com/getpaseo/paseo/blob/v0.17.6/docs/architecture.md#L184-L196) · [容器与运行契约](https://github.com/getpaseo/paseo-relay/blob/74de39d0498525436fababc49868ddebac6f8d2e/README.md) | 可以自跑主机服务并用私网配对。完整 Connect 也有公开部署说明，涉及 Cloudflare Worker、隧道资源、数据库、Clerk 及客户端构建配置。[部署说明](https://github.com/pingdotgg/t3code/blob/v0.1.13/infra/relay/README.md#L77-L91) · [构建配置](https://github.com/pingdotgg/t3code/blob/v0.1.13/docs/operations/02_connect-setup.md#L5-L16) |

## Magpie 目前验证到哪一步

- **局域网用量**使用手机配置的 Magpie HTTPS 网关。**已配对用量**通过加密会话请求伴随服务，由它检查该手机的用量权限，再请求 Mac 上的网关。两条入口的数据都来自网关，使用各自的授权。[用量契约](../usage/README.md) · [伴随服务请求处理](../../magpie-plugin/host.mjs)
- **配对原型**复用了 Paseo 0.16.2 的 v2 路由和 `protected` 通道。11 月 25 日，Android 真机经 USB 和本地中继完成实体扫码，iPhone 真机经私网转发接入测试中继，验证扫码、读取主机名、重连及撤销后拒绝重连。11 月 26 日和 27 日，Android 开发版分别用 USB 加本地中继验证了原 Codex 会话续聊和真实用量。两项数据测试的配对资料由测试注入。公网 `wss`、蜂窝和 Wi-Fi 切换仍待双端真机验收。[Android 配对](../phone-android.md) · [iOS 联调说明](../../magpie-ios/README.md) · [插件协议](../../magpie-plugin/README.md)
- **当前插件入口**使用回环测试地址，配对 offer 只包含一个中继端点且要求中继在线才发码。接入公网需要让伴随服务和新配对码使用同一个可达的 `wss` 端点。原测试配对保存的回环端点需要更新或重新配对。[插件启动入口](../../magpie-plugin/companion.mjs) · [配对实现](../../magpie-plugin/host.mjs)

## 公网内测如何验收

1. **先确认数据来自在线 Mac。** 使用自托管中继和固定的 TLS 域名。Mac 连家用网络，Android 与 iPhone 分别断开 USB、关闭 Wi-Fi，用 4G/5G 完成配对并读取 Mac 名称。再按该设备的已配对授权查询，核对刚产生的一条测试用量或会话更新与 Mac 一致。主机名验证链路，新记录验证数据来源和刷新行为。
2. **再验证原授权和断线恢复。** 在异地 Wi-Fi 重复读取，切换 Wi-Fi 与蜂窝，关闭并重开 App，确认原设备身份能恢复连接。暂停并恢复伴随服务，确认在线状态变化。Mac 关闭用量权限后检查用量拒绝，撤销设备后检查已有连接和新连接都无法读取。验证续聊时，在原会话核对重试后实际执行次数。
3. **让中继费用可观察。** 记录两侧连接、断线重连、转发字节与错误。中继层的内测准入和使用额度独立于 Mac 的设备授权，因为流量在到达 Mac 前已进入中继。运行记录保留必要的脱敏指标。[Paseo Relay 就绪与指标](https://github.com/getpaseo/paseo-relay/blob/74de39d0498525436fababc49868ddebac6f8d2e/README.md#L116-L126)

家庭直连是后续独立验收项。启用时应在公网中继不可用、USB 拔掉的情况下验证同网首次配对和重开后读数据。公网路线与局域网路线并存时，在同一台 Mac 授权下再验证离家回退与回家切回。
