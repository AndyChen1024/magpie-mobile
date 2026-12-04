# Magpie 连接手机

这是 Magpie 手机版的 macOS 配套插件，支持扫码配对、查看已授权设备和撤销授权。插件和参考客户端复用 Paseo 0.16.2 的 v2 中继路由与 protected 加密通道。Mac 端用设备的 Ed25519 签名核验授权，并在每次读取时重新检查权限。

## 安装和打开

在 Mac 的 Magpie 中打开「插件 → 发现」，搜索「连接手机」或 `magpie-connect-phone`。也可在「添加插件」中输入 `github:AndyChen1024/magpie-connect-phone`。安装后从侧栏打开「连接手机」并使用下方第 3 步完成配对。GitHub Topic 发现的条目会显示「未审核」。[插件发布仓库](https://github.com/AndyChen1024/magpie-connect-phone) · [Magpie 发布与上架说明](https://usemagpie.ai/docs/zh/plugins#publish)

曾从 `github:AndyChen1024/magpie-mobile` 安装的用户，可在旧插件页关闭后台连接、移除旧条目，再添加新地址并重新开启。继续使用同一个 Magpie 数据目录可沿用设备授权。

本地开发可以使用下列步骤从源码安装。

1. 用 Node.js 和 npm 准备自包含的插件目录。在 `magpie-plugin/` 中运行：

   ```sh
   npm ci --ignore-scripts
   npm run package
   ```

2. 把 `dist/` 放在会长期保留的位置，用 Magpie CLI 安装该本地目录。CLI 记录路径，运行时从该目录加载插件。

   ```sh
   /Applications/magpie.app/Contents/MacOS/magpie plugin add "$PWD/dist"
   ```

3. 启动 USB 本地中继或配置双方可达的 WSS 中继后，在 Magpie 侧栏打开「连接手机」，点击「开启后台连接」。显示「Mac 中继：已连通」后，点击「生成配对二维码」，然后在手机的「更多 → 连接手机」扫码。二维码两分钟内有效，仅可使用一次。重新生成会使旧码失效，也可手动取消。
4. 停用前在插件页面点击「关闭后台连接」，再到 Magpie「插件」停用或移除。后台任务由用户的 macOS LaunchAgent 管理，关闭窗口或退出 Magpie 后继续运行。关闭后台任务后会保留设备列表，重新开启后可以继续使用原授权。若已经移除了插件，可用原目录重装并关闭后台任务。

第一次开启后台连接会注册一个用户级 LaunchAgent。它使用此版本 Magpie 运行插件所用的 Bun，插件目录或 Bun 路径改变后可关闭再开启以更新任务。桌面管理页面默认使用 `127.0.0.1:18647`。如有端口冲突，退出当前隔离实例后通过 `magpie plugin options <本地插件路径> '{"port":18657}'` 设置空闲端口。授权与主机密钥位于 `magpie data` 所示文件目录的 `connect-phone/` 中，目录权限为 `0700`，文件权限为 `0600`。

## 配置 Paseo 中继

本地候选包支持 `relayUrl` 插件选项。缺省使用 `ws://127.0.0.1:18400/ws`，可继续按下文使用 USB 转发。明文 WS 仅允许 `127.0.0.1` 和 `[::1]`。跨网络时使用 Mac 与手机均可访问、证书均受信任的 Paseo WSS 中继。路径可省略或使用 `/ws`，WSS 默认端口为 443。

切换时先在插件页关闭后台连接，再用 Magpie CLI 设置已安装插件的选项。例如从本地插件源码目录运行下列命令，用自己的域名替换示例，并在同一个 JSON 对象中保留已有的 `port` 等选项。

```sh
/Applications/magpie.app/Contents/MacOS/magpie plugin options "$PWD/dist" \
  '{"relayUrl":"wss://relay.example.com/ws"}'
```

重启 Magpie 并重新开启后台连接。页面若显示「等待应用配置」，先关闭旧后台连接，再开启。显示「已连通」后生成新码，在 Android「更多 → 连接手机」重新扫码以更新中继地址。同一设备密钥保留已有用量授权。返回 USB 时移除 `relayUrl` 或设为缺省地址，再按相同步骤重新扫码。

## 设备权限与数据

配对和后续访问通过 Paseo 的端到端加密通道。每台设备的用量访问在 Mac 上单独授权。开启后，插件从本机 Magpie 网关读取用量并将协议约定的字段发送给该设备。

Codex 访问默认关闭。Mac 上明确开启后，已授权设备可查看本机 Codex 会话标题和历史，并向选中的会话发送追问。追问使用本机 Codex 的只读沙箱，回答和会话内容会回传到手机。关闭访问或撤销设备可收回对应权限。

## 发布包与推荐目录

在 `magpie-plugin/` 运行 `npm ci --ignore-scripts` 和 `npm run package`，再运行 `npm pack ./dist --dry-run` 核对 npm 包内容。`dist/` 自带依赖，可直接装到本地 Magpie。`npm pack ./dist` 生成的归档包含插件运行文件、README 和许可证，安装时由 Bun 获取清单里的依赖。

用已验收的版本在 npm 发布 `magpie-connect-phone` 后，可向 `magpie-community/plugins` 提交 PR，在 `registry.json` 添加同名 `kind: "page"` 条目。自有仓库发布的条目省略 `community`。收录后可按名字搜索推荐目录中的条目。[Magpie 发布与上架说明](https://usemagpie.ai/docs/zh/plugins#publish) · [推荐目录](https://github.com/magpie-community/plugins/blob/main/registry.json)

## 本地复现

以下命令从 `magpie-plugin/` 执行。测试使用 Docker Desktop、两个独立的设备身份和一个隔离的 Magpie 配置。普通安装也可以只启动下列中继，再从自己的 Magpie 打开插件。

### 启动中继

已有 `magpie-paseo-relay-e2e:5f4b7636-arm64` 镜像时可直接使用。全新环境在 Apple Silicon 上按已验证的 Dockerfile 从固定官方提交构建：

```sh
export PLUGIN_DIR="$PWD"
export PHONE_LAB="$(mktemp -d /private/tmp/magpie-phone.XXXXXX)"
chmod 700 "$PHONE_LAB"
mkdir "$PHONE_LAB/relay"
relay_rev=5f4b7636af41a85ef20200c0b7e99dd1ea2ee1f2
curl -fLsS "https://codeload.github.com/getpaseo/paseo-relay/tar.gz/$relay_rev" \
  | tar -xz --strip-components=1 -C "$PHONE_LAB/relay"
docker build --platform linux/arm64 -f "$PLUGIN_DIR/tools/relay.Dockerfile" \
  -t magpie-paseo-relay-e2e:5f4b7636-arm64 "$PHONE_LAB/relay"
docker run --rm -d --name magpie-phone-lab -p 127.0.0.1:18400:4000 \
  magpie-paseo-relay-e2e:5f4b7636-arm64
curl --noproxy '*' -fsS http://127.0.0.1:18400/ready
```

### Android 真机通过 USB 扫码

本地中继绑定在 Mac 的 `127.0.0.1:18400`。使用 USB 连接 Android 真机，开启并授权 USB 调试后，在 Mac 运行：

```sh
adb reverse tcp:18400 tcp:18400
adb reverse --list
```

这会把手机回环地址的 `18400` 端口转发到 Mac 的同一端口。重新插拔 USB 后，如果列表里没有这条映射，请再次运行 `adb reverse tcp:18400 tcp:18400`。等待插件页面显示「Mac 中继：已连通」，点击「生成配对二维码」，然后在 Android Magpie 的「更多 → 连接手机」扫码。

### 使用隔离的 Magpie

在另一个终端导出同一个 `PHONE_LAB` 和 `PLUGIN_DIR`。复制应用可以在自己的 Magpie 已打开时使用独立的应用标识。在本地 App 副本上使用临时签名：

```sh
mkdir -p "$PHONE_LAB"/{home,config,data,state,cache,codex}
ditto /Applications/magpie.app "$PHONE_LAB/Magpie Phone Lab.app"
/usr/libexec/PlistBuddy -c 'Set :CFBundleIdentifier com.magpie.phone.lab' \
  "$PHONE_LAB/Magpie Phone Lab.app/Contents/Info.plist"
codesign --force --sign - "$PHONE_LAB/Magpie Phone Lab.app"
(
  export HOME="$PHONE_LAB/home" XDG_CONFIG_HOME="$PHONE_LAB/config"
  export XDG_DATA_HOME="$PHONE_LAB/data" XDG_CACHE_HOME="$PHONE_LAB/cache"
  export XDG_STATE_HOME="$PHONE_LAB/state" CODEX_HOME="$PHONE_LAB/codex"
  export MAGPIE_NO_ACCOUNTS=1 MAGPIE_ADDR=127.0.0.1:18654
  magpie_lab="$PHONE_LAB/Magpie Phone Lab.app/Contents/MacOS/magpie"
  "$magpie_lab" plugin add "$PLUGIN_DIR/dist" &&
  "$magpie_lab" app
)
```

若使用已有的 Bun，可在子 shell 里设置 `MAGPIE_BUN` 为其绝对路径。复现重启时可再运行同一子 shell，已存在的配置与授权目录会继续使用。也可在隔离配置中运行同版本的 `magpie web --addr 127.0.0.1:18645 --no-open` 验证页面代理路径，登录链接只在本机打开。

### 配对、重连和撤销

「已授权设备」保留已保存的访问权限。设备显示「当前已连接」时，表示至少有一个已认证会话。手机离线后授权仍保留，新安装可扫码配对。需要收回旧设备权限时，在列表中点击「撤销」。

打开「连接手机」，开启后台连接并等待「Mac 中继：已连通」。点击「生成配对二维码」，在页面选中并复制配对链接。用不回显的输入写进临时文件：

```sh
umask 077
printf '粘贴配对链接后按回车 '
IFS= read -r -s phone_pair_link
printf '\n'
printf '%s\n' "$phone_pair_link" > "$PHONE_LAB/pair-link"
unset phone_pair_link
node tools/test-client.mjs "$PHONE_LAB/phone-a.json" pair "$PHONE_LAB/pair-link" "Test phone A"
rm -f "$PHONE_LAB/pair-link"
```

成功时客户端输出 protected 模式、请求 ID 和由 Mac 生成的回执。用原设备文件反复读，每次生成新的请求 ID 和回执：

```sh
node tools/test-client.mjs "$PHONE_LAB/phone-a.json" read
```

- 切到 Magpie 的其他页面后再读一次，核对 ID 和回执变化。需要在本机终端查看名称时，可给 `read` 附加 `--show-name`。
- 退出并重启 Magpie，在重新打开插件前再读一次。原设备文件即可重连。
- `docker stop magpie-phone-lab` 后，页面显示「未连接」，客户端读失败。重新执行上面的 `docker run` 并等页面显示「已连接」，再用原文件读。
- 可生成另一个配对码，将 `phone-a.json` 和设备名换成另一组。回到原页面撤销 A，再用 A 的原文件读，预期退出码为 1，返回 `device_not_authorized`。B 仍可读取。
- 测完后在页面关闭后台连接，退出隔离 Magpie 并停止该测试容器。临时目录含设备私钥和本地测试身份，完成后删除该目录。

## 已验证环境

| 组件 | 本地验证版本 |
| --- | --- |
| Magpie | macOS 0.1.4759，发布提交 `95e6a4180866afde186e0f1a25369388c7fd7e7f` |
| 插件与运行时 | 0.1.0，Bun 1.2.18，参考客户端 Node.js 24.15.0 |
| Paseo | relay/e2ee 与 protocol 0.16.2，上游发布提交 `2ee30f4164af42ba209236ab3a31bf9532592fc3` |
| Elixir 中继 | 官方提交 `5f4b7636af41a85ef20200c0b7e99dd1ea2ee1f2`，release 0.1.0，Linux ARM64，Elixir 1.20.2 / Erlang 29.0.2，Docker 29.8.2 |

Magpie 的页面服务在加载页面时可拉起插件宿主。隔离探针销毁 iframe 后，宿主仍能经中继回答新请求。插件宿主按需启动并随 Magpie 进程结束，首版用独立后台任务保障退出及重启期间的访问。[Magpie v0.1.4759 页面服务](https://github.com/yetone/magpie/blob/95e6a4180866afde186e0f1a25369388c7fd7e7f/internal/gui/pluginpage.go)

Paseo 的 protected 握手验证主机公钥，客户端握手密钥是临时的。原 daemon 使用共享口令或本机凭据准入，准入身份是 owner。首版伴随服务直接复用同版本的端到端加密库和中继，提供独立的设备准入与主机名称接口。Paseo daemon 0.16.2 的原生接口在本轮用于源码核对。[Paseo 握手实现](https://github.com/getpaseo/paseo/blob/2ee30f4164af42ba209236ab3a31bf9532592fc3/packages/relay/src/secure-channel.ts) · [Paseo 准入实现](https://github.com/getpaseo/paseo/blob/2ee30f4164af42ba209236ab3a31bf9532592fc3/packages/server/src/server/session-admission-auth.ts)

| 项目 | 本地验收结果 |
| --- | --- |
| 首次配对 | 参考客户端读取同一页面的配对链接，配对后返回与系统 ComputerName 相符的名称，用过的配对码被拒绝。 |
| 关闭页面后读取 | 原生窗口切离页面及 Web 界面销毁 iframe 后均收到新回执。最终打包版的首次读取请求为 `445154f7…`，销毁页面后为 `c8ac4bfc…`。 |
| 重启恢复 | 退出及重启原生 Magpie 后、再次打开页面前，原设备均可读取。后台任务进程单独重启后仍保留设备授权和撤销结果。 |
| 中继恢复 | 停止容器时页面显示「未连接」且客户端读失败。恢复容器后页面显示「已连接」，原设备无需重新配对。 |
| 设备撤销 | 从页面撤销 A 后，A 的当前连接和新连接都收到 `device_not_authorized`，B 仍可读取。 |

## Android 接口

扫码解析 `magpie-mobile://pair#offer=…&ticket=…`。`offer` 是 Base64URL 编码的 UTF-8 JSON，采用 Paseo offer v2。保存 `serverId`、`daemonPublicKeyB64`、`relay.endpoint`、`relay.useTls`、`minimumSecurityMode` 和设备 Ed25519 私钥。配对完成后丢弃单次 `ticket`。设备私钥使用 Android 安全存储，局域网用量凭据继续由现有模块管理。

1. 通过 `buildRelayWebSocketUrl` 等价实现连接中继的 `/ws`，使用 `role=client`、`serverId`、`v=2`。要求 Paseo protected，校验配对给出的 Mac 公钥。加密通道建立后，服务端发送带 `serverId` 和随机 `nonce` 的 `challenge`。
2. 初次发送 `device.pair`，字段为 `v: 1`、`id`、`ticket`、`label`、`publicKey`、`signature`。重连时对新挑战发送 `device.auth`，字段为 `v: 1`、`id`、`publicKey`、`signature`。公钥为 Ed25519 原始 32 字节的无填充 Base64URL，签名为 64 字节的同种编码。
3. 使用设备私钥签名 UTF-8 文本。依次用 LF 拼接 `magpie-connect-phone/v1`、`serverId`、`nonce`、操作名、`publicKey`、`ticket`。重连时最后一项为空，因此签名文本以 LF 结尾。
4. 授权回执返回 `deviceId`。然后发送 `{"v":1,"type":"host.get","id":"每次新建"}`，核对回执中的同一 `id`、`hostId`、`displayName`、`receipt`。收到 `device_not_authorized` 时提示需要重新配对。[协议](protocol.mjs) · [参考客户端源码](https://github.com/AndyChen1024/magpie-mobile/blob/main/magpie-plugin/tools/test-client.mjs)

### 已配对设备的用量

Mac 的「已授权设备」列表可单独开启或关闭每台设备的用量访问。已有设备默认关闭。生成配对码前可为本次新设备勾选「允许本次配对的新设备查看用量」，生成后复位。用同一设备密钥重新配对会保留现有权限，完整撤销设备会清除权限。

已通过 `device.pair` 或 `device.auth` 的手机，可在同一 protected 会话发送 `usage.summary`（顶层 `period`）或 `usage.requests`（顶层 `period`、`offset`、`limit`）。`period` 取 `today`、`7d`、`30d`，请求明细从 `offset: 0` 开始，传 `limit: 50`。成功返回原 `type: "result"` 信封中的 `{usage: {...}}`。明细保留 `offset`、`total` 和 `rows`，用 `offset + rows.length` 计算下一页。为适应 Android 的 protected 帧限制，单页可能少于 50 条。

概览的可选字段包含缓存读写、推理、主机给出的完整时间桶序列，以及按 token 排序的最多五个 Agent 和模型。同名模型的各条路由合计排名。请求行可另含供应商、请求和响应模型、token、耗时及取消／失败标记。`usage` 只包含协议白名单字段，错误正文、请求内容、账号、密钥、IP 和本机路径留在主机。结果按完整 JSON 信封计算 UTF-8 长度，上限为 6,120 字节。空间不足时保留基础数据，趋势按完整序列处理，分组保留排名靠前的条目。扩展字段在旧版插件响应中可以省略。

| 错误 | 含义 |
| --- | --- |
| `device_not_authorized` | 设备会话未获授权、已撤销或被重新配对替换 |
| `usage_permission_denied` | 设备用量访问关闭，或查询期间权限被撤销 |
| `usage_unavailable` | 当前本机网关不可用，或响应不符合契约 |
| `invalid_request` | 已授权的查询参数不合法 |
| `unsupported_request` | 旧版 Mac 插件未实现此协议 |

插件只向回环网关发出 `GET /v1/magpie/usage` 和 `GET /v1/magpie/usage/requests`。以 Magpie 插件宿主给出的 `MAGPIE_ADDR` 为准，缺省为 `127.0.0.1:3425`。本机保存的地址随页面服务初始化更新，切换端口或预设后应打开对应实例的「连接手机」页面。手机直连的手动 HTTPS 用量入口由 Android 独立处理。

真实验收时，在隔离的 Magpie 实例加载本轮插件包，关闭再开启其后台连接以运行新版 companion。使用 Android 真机可达的测试中继与隔离设备身份，检查旧设备默认拒绝、打开后能加载概览及连续两页明细、关闭后刷新被拒绝、保留密钥重新配对后权限保持，以及完整撤销后会话和重连均被拒绝。对照同一 Magpie 网关、时间范围和稳定的测试用量记录，并检查配置非默认回环端口后仍查询对应实例。

公网真机验收需配置两端可达的 WSS 中继，拔掉 USB 并关闭手机 Wi-Fi。用蜂窝网络扫码后，对照同一时间范围的已授权用量记录，再关闭 Mac 插件页、重开 Android App，用同一设备身份取得新回执。最后核对在 Mac 撤销设备后，当前连接与重连均被拒绝。
