# Magpie Mobile iOS

## 查看用量

「更多 → 用量」默认从已配对的 Mac 读取概览和请求明细。在 Mac 的「连接手机」中为当前 iPhone 开启用量权限，再在手机上重试。也可以切换到「手动 HTTPS」，输入网关地址和密钥。网关使用私有 CA 时，可在连接表单导入一张 PEM 或 DER 证书。App 将 CA 随连接保存在钥匙串中，校验证书链和主机名，并仅将它用于该 HTTPS 地址和端口。未导入时使用 iOS 系统信任。

真机联调时，先确认 iPhone「用量」页可以选择「已配对 Mac」。选中后核对概览和请求列表，有更多记录时点「加载更多」核对下一页。在 Mac 关闭这部手机的用量权限后，到 iPhone 点刷新，概览和请求都应清除。再次授权并重试即可恢复。若在 Mac 撤销整台设备，iPhone 需要重新配对。

## 继续 Codex 会话

配对后，在 Mac 的「连接手机」启用 Codex 访问，再打开 iOS「会话」。可打开原会话、加载历史消息、发送追问并查看增量回复。Mac 继续用原会话运行只读 Codex。送达未知时，App 先查询 Mac 的记录，用户也可以在会话中再次核验。此功能需要包含 Codex 会话接口的 [Mac 插件](../docs/codex-sessions.md) 和从同一检出生成的 MagpieShared。

## 构建

使用 Apple Silicon Mac、Xcode 27.2 和 JDK 25；设置 `JAVA_HOME` 指向已有的 JDK 25（也可使用 Android Studio 随附的兼容 JDK）。工程使用 Xcode 27 的 `project.xcproj` 格式，旧版 Xcode 不能作为本工程的构建环境。以下命令均在仓库根目录执行。

从同一检出生成两个配置的共享 framework：

```sh
./magpie-android/gradlew -p magpie-android --no-daemon \
  :shared:assembleMagpieSharedDebugXCFramework \
  :shared:assembleMagpieSharedReleaseXCFramework
```

应用最低支持 iOS 16.4，与 [Paseo 的 App Store 兼容性要求](https://apps.apple.com/us/app/paseo-remote-coding-agents/id6758887924) 对齐。打开 `magpie-ios/magpie-ios.xcodeproj`，选择 `magpie-ios` Scheme。

Xcode 根据配置分别读取 `shared/build/XCFrameworks/debug/MagpieShared.xcframework` 和 `shared/build/XCFrameworks/release/MagpieShared.xcframework`。需要自定义路径时，设置 `MAGPIE_SHARED_XCFRAMEWORK` 为兼容当前源码、配置和目标架构的完整 XCFramework 路径。共享模块提供设备 arm64 和模拟器 arm64 切片，不支持 Intel 模拟器。

Debug 缺少 framework 时保留「查看示例用量」和测试 fixture 入口，真实用量连接不可用。Release 必须能导入并链接 MagpieShared；缺少或无法导入时编译报 `Release requires MagpieShared`，不再生成只有演示能力的安装包。模块接口或链接不匹配也会由编译器或链接器报错。

构建未签名的设备 Release（此产物不能直接安装到真机）：

```sh
xcodebuild -project magpie-ios/magpie-ios.xcodeproj -scheme magpie-ios \
  -configuration Release -destination 'generic/platform=iOS' \
  -derivedDataPath build/ios-release CODE_SIGNING_ALLOWED=NO build
```

真机运行需要设备签名。使用手动 HTTPS 时，网关证书需由 iOS 系统或为该地址导入的 CA 信任。

## 测试

`magpie-ios` Scheme 的 Test 动作包含平台单元测试和界面测试。当前 Xcode 随附的 XCTest 要求 iOS 17.0 或更新版本，运行 Test 时请选择满足该版本的设备或模拟器。界面测试用合成数据验证连接、受限概览、请求详情及分页重试。连接 MagpieShared 的测试用受控 HTTP 响应验证真实共享模块和 Swift 传输的接口。局域网系统授权、真实证书信任和主机数据核对在真机执行。

先生成 Debug XCFramework，再列出本机可用的模拟器，替换下面的 `SIMULATOR_UDID` 后运行整个 Scheme：

```sh
xcrun simctl list devices available
xcodebuild -project magpie-ios/magpie-ios.xcodeproj -scheme magpie-ios \
  -configuration Debug -destination 'platform=iOS Simulator,id=SIMULATOR_UDID' \
  -derivedDataPath build/ios-tests -resultBundlePath build/ios-tests.xcresult \
  -parallel-testing-enabled NO CODE_SIGN_IDENTITY=- DEVELOPMENT_TEAM= test
```

模拟器测试使用 ad-hoc 签名，不需要开发者账户；不要对测试传 `CODE_SIGNING_ALLOWED=NO`，否则 Keychain 用例可能报 `secureStorage`。再次运行前移走或删除上次的 `build/ios-tests.xcresult`，Xcode 要求结果目录尚不存在。

[Mobile checks](../.github/workflows/checks.yml) 使用公开的 ARM64 `xcode-27` runner，显式选择 Xcode 27.2 和 iOS 27.2 模拟器，先确认缺框架的 Release 编译报预期错误，再从同一 checkout 生成 Debug/Release XCFramework，运行平台及 UI 测试，再构建 unsigned Release。该 runner 当前为预览镜像，版本与可用性见[官方软件清单](https://github.com/actions/runner-images/blob/main/images/macos/xcode-27-arm64-Readme.md)。CI 保留 XCTest 结果供排查，测试数据为合成数据和受控 HTTP 响应，不连接真实网关。

## 连接手机

在 iOS 的「更多 → 连接手机」扫描 Mac 版 Magpie 的配对码，或复制链接后在同一页使用系统粘贴按钮。配对成功后显示 Mac 名称。「刷新 Mac 名称」会发起新的读取。离线时可以重连或重新扫码，替换配对失败后仍可用原配对重连。返回前台或重开 App 时会用钥匙串中保存的身份重新授权。Mac 撤销后，下一次读取或重新授权会提示重新配对。

联调以 [Mac 插件的本地复现步骤](../magpie-plugin/README.md#本地复现)为起点。模拟器用 Debug 构建，可直接粘贴 `127.0.0.1:18400` 中继生成的配对链接。配对码有效期为两分钟。连接正常后，在 Mac 切出插件页、在手机刷新名称并重开 App，再从 Mac 撤销设备分别验证当前连接和重连。

真机的回环地址指向手机本身。请在隔离的测试副本中把 offer 的中继端点设为真机可达的局域网地址，并确认该地址转到测试中继。在真机打开扫码时允许相机权限，使用局域网地址时按系统提示允许本地网络访问。Debug 允许回环和 RFC 1918 IPv4 地址上的 `ws` 测试中继，仍要求 Paseo protected；Release 要求 `wss`。工程保留系统 ATS 默认配置。[Apple 本地网络权限说明](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)

`PhoneConnectionTests` 覆盖配对链接、签名文本、回执匹配、钥匙串恢复，以及 Paseo 0.16.2 的握手和记录字节。联调只记录请求 ID 和回执的截断前缀，以及错误码和名称是否匹配，配对链接、票据和二维码只在配对时使用。
