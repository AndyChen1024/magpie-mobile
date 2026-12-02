# Android 继续 Codex 原会话

本地实现支持经已授权的手机加密连接，查看 Mac 的 Codex 会话与历史、发送追问、显示增量回答并核对送达。Android 使用 KMP `shared/codex` 控制状态；Mac 插件使用本机 `codex app-server`，协议核对版本为 **0.170.0**。不依赖演示会话数据。

## 使用与权限边界

Mac 的「连接手机」页面中，展开「可选设置 · Codex 访问」后可设置 Codex 权限，默认关闭。只有 Mac 本机能开启；手机不能修改 Codex 路径、工作目录、审批或沙箱策略。开启后，已授权设备可查看该 Codex home 的会话，**不是按项目细分授权**。不需要访问时应在 Mac 关闭。

追问恢复原 thread ID，不另建同名会话。主机在恢复与发送时固定 `read-only` 文件沙箱、`networkAccess=false`、`approvalPolicy=never` 和 `approvalsReviewer=user`。禁用 MCP、插件、搜索及其他不需要的功能，并检查生效配置；不支持的审批直接拒绝。只读不是“没有任何工具”：沙箱内仍可有读取型命令。此版本不支持手机批准写文件、提权或执行任意 shell。

会话正由本主机或上游报告为活跃时拒绝追问。不同进程之间的 Codex 会话锁定能力取决于上游；不要让桌面和手机同时向同一原会话发送。

## 送达与恢复

- 手机先保存待发送记录，再发消息；主机先落盘 operationId，再启动 turn。
- 回执丢失先核对，不自动重发。相同操作ID和正文只能执行一次，冲突正文拒绝。
- 主机重启后旧事件不可重放时，客户端通过原会话历史补齐。
- 历史核对达到每次查询预算或临时失败，保留「送达未知」，可再次检查；不能当作「未送达」。
- 主机去重记录保留30天，最多500条；保证期内满额拒绝新操作，不淘汰后重复执行。手机待发送记录有效期7天，过期后不自动重试。
- 历史分片用设备和会话绑定的稳定快照；游标过期后需要刷新。

主机方法：`codex.status`、`codex.sessions.list`、`codex.session.read`、`codex.turn.send`、`codex.turn.get`。推送为 `codex.turn`，按 operationId、epoch 和 seq 关联；回执与事件可乱序。请求和流消息仍使用既有 protected 通道，每次返回敏感数据前复核设备授权。

## 构建与自动化

从仓库根目录执行，JDK版本应满足当前Gradle/AGP要求：

```sh
(cd magpie-plugin && MAGPIE_CODEX_REAL=1 npm test)
(cd magpie-android && ./gradlew :app:assembleDebug :app:testDebugUnitTest :shared:testAndroidHostTest)
```

`MAGPIE_CODEX_REAL=1` 用例运行真正的 Codex app-server，**模型API仍是本地受控替身**，不消耗真实模型或读取用户会话。普通 `npm test` 缺少该开关时跳过此用例。打包运行 `npm run package` 会替换 `magpie-plugin/dist/`；已有后台服务使用该路径时，应先安排停用，不要在测试时覆盖运行版本。

独立实验包，不覆盖已有App或配对：

```sh
(cd magpie-android && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest \
  -PphoneTestApplicationId=com.andychen.magpie_android.continuationtest)
adb -s "$ANDROID_SERIAL" install -r -t magpie-android/app/build/outputs/apk/debug/app-debug.apk
adb -s "$ANDROID_SERIAL" install -r -t magpie-android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$ANDROID_SERIAL" shell am instrument -w \
  com.andychen.magpie_android.continuationtest.test/androidx.test.runner.AndroidJUnitRunner
```

使用 `aapt dump badging` 确认 applicationId 和 `Magpie Continuation Test` 名称后才安装。默认构建仍为原 package。设备要解锁；不能通过清数据或覆盖原配对来绕过隔离。

Debug 可以用 `--ez codex_fixture true` 启动 MainActivity，演示受控会话。页面有测试数据标记；Release 不支持此入口。

## 真机端到端测试

`CodexHostIntegrationTest` 是显式启用的实验用例，默认跳过。它只允许独立 `continuationtest` 包，测试票据不写入 `PhoneProfileStore`。主机准备工具为 `magpie-plugin/tools/android-codex-lab.mjs`，必须使用仓库 `build/` 内全新且权限受限的目录。`standin` 使用模型替身；`live` 会使用本地 Codex 登录的临时副本，并产生真实模型调用。不要在已有实验目录重复运行或重复发送。

工具输出只有中继端口、模式和会话哈希。私密 `phone-config.json` 包含短期配对票据，不能打印、提交或放入公开报告；需通过 `adb run-as` 写入独立实验包的 `files/codex-lab.json`，为该端口新增USB reverse，再以 `-e codex_lab true -e class com.andychen.magpie_android.codex.CodexHostIntegrationTest` 执行。源码内给出具体接口；整个过程不读取原App配对数据。

结束后核对隔离rollout的原thread ID、cwd、追问数量和完成turn数；撤销实验设备、停止本轮服务、移除仅本轮reverse映射，删除临时登录副本及实验状态。首次运行需要人工确认模型登录和设备状态。

## 已验证与尚未验证

2026-11-26：三星 SM-S9280 / Android17 / API37，独立实验安装完成受控UI回归与真实模型原会话追问。原thread标识不变，追问和答复各一次；Mac端持久化共两个完成turn。

真实联调走 **USB ADB reverse + Node测试中继**，不是Wi-Fi直连、蜂窝或官方公网中继。配对输入由测试注入，不算实体镜头扫码。真实短答复测试未单独断言增量分段数量；长输出、真实网络切换、iOS会话界面、桌面TUI重开和生产工作会话仍需后续验收。历史连接/扫码验收见[Android连接说明](phone-android.md)。
