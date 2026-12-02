# Magpie「连接手机」插件的发现与分发

2026-11-27 核对。目标是在 macOS Magpie 的「插件 → 发现」找到并安装 Magpie 手机版的 Mac 配套插件。

| 核对对象 | 版本或提交 |
| --- | --- |
| Magpie | [v0.1.4936](https://github.com/yetone/magpie/releases/tag/v0.1.4936)，提交 `cd6d110eca72feb0a0c71bf870324c25de3e78e3`，实装使用 Bun `1.4.5` |
| 插件源码 | Magpie Mobile [v0.1.0-alpha.4 `6fec223`](https://github.com/AndyChen1024/magpie-mobile/tree/6fec223c0ef8af3ece8bafbd4f4b9e31595ee4b9/magpie-plugin)，插件版本 `0.1.1-alpha.1` |
| 插件分发 | [magpie-connect-phone `9c7ed0d`](https://github.com/AndyChen1024/magpie-connect-phone/commit/9c7ed0d81d8e8f968d13ea77ba93ad1177b2b7a5) |
| 目录生成逻辑 | [magpie-community/plugins `11c919ce`](https://github.com/magpie-community/plugins/commit/11c919ce8e2cc372d8be1b386ad8da21ad91fa89) |

## 安装与迁移

**发现页的发布来源为 `AndyChen1024/magpie-connect-phone`。** 在 Mac 的 Magpie 打开「插件 → 发现」，搜索「连接手机」或 `magpie-connect-phone`。目录刷新前也可在「添加插件」中输入 `github:AndyChen1024/magpie-connect-phone`。安装后从侧栏打开「连接手机」。[Mac 插件发布仓库](https://github.com/AndyChen1024/magpie-connect-phone)

从旧的 `github:AndyChen1024/magpie-mobile` 添加过插件时，在旧插件页关闭后台连接、移除旧条目，再添加新地址并开启后台连接。沿用同一个 Magpie 数据目录时，设备授权保留在数据目录中。完成手机配对仍需两端可达的中继。[插件使用说明](../../magpie-plugin/README.md#安装和打开) · [跨网中继调研](cross-network-relay.md)

## 源码与分发

Android、iOS、共享层和插件在 `magpie-mobile` 一起开发。GitHub 类型的发现页条目将整个默认分支交给 Bun 安装。首次将移动端源码仓库注册为插件时，安装目录实测包含 81 个 Android 文件、68 个 iOS 文件及 13 个共享层文件。在 Git 安装候选的根清单设置 `files` 后计数相同。[发现页安装来源规则](https://usemagpie.ai/docs/zh/plugins#publish) · [Bun 安装调用](https://github.com/yetone/magpie/blob/v0.1.4936/internal/plugin/store.go#L921-L930)

独立发布仓库的内容来自已验收的 `magpie-plugin/`。发布时按对应提交的打包清单取运行代码、页面和图标，再加版本及依赖清单、依赖锁、许可证和简明说明。根清单的 `main` 指向 `index.mjs`，页面指向 `page.html`，保留 `magpie.page.service`，并用 `magpie-page` 关键词使目录将它归为页面插件。仓库简介带中文名和用途，供目录搜索。[插件原始清单](../../magpie-plugin/package.json) · [独立发布清单](https://github.com/AndyChen1024/magpie-connect-phone/blob/9c7ed0d81d8e8f968d13ea77ba93ad1177b2b7a5/package.json) · [页面分类](https://github.com/yetone/magpie/blob/v0.1.4936/internal/plugin/github.go#L470-L495) · [搜索字段](https://github.com/yetone/magpie/blob/v0.1.4936/internal/gui/assets/plugins.js#L1087-L1099)

## 验收结果

- **GitHub 配置。** 插件仓库公开 `main` 含根清单并设有 `magpie-plugin` Topic。移动端源码仓库已撤掉该 Topic 和根插件清单。按维护者搜索插件 Topic，结果只有独立插件仓库。[移动端迁移提交](https://github.com/AndyChen1024/magpie-mobile/commit/7e0f807ef2a885802e47f6855f760e84a1a82152) · [插件仓库](https://github.com/AndyChen1024/magpie-connect-phone)
- **实际安装。** 在干净配置从 `github:AndyChen1024/magpie-connect-phone` 安装。17 个分发文件逐个与已验收候选一致，页面显示为「连接手机」，Bun 能导入页面服务。安装目录包含的 Android、iOS、共享层文件数均为 0。
- **发现目录。** 使用公开仓库及上游生成脚本重建该账号下的目录，只得到 `github:AndyChen1024/magpie-connect-phone`，分类为 `page`，两个预期搜索词均匹配。将同样的目录字段交给隔离 Magpie，发现页接口返回该条目，按条目的地址安装后取得「连接手机」页面。正式目录核对时仍使用迁移前的快照。等目录重新生成后，核对独立插件可搜索且移动端仓库无条目。[目录脚本](https://github.com/magpie-community/plugins/blob/11c919ce8e2cc372d8be1b386ad8da21ad91fa89/scripts/tagged.mjs#L83-L132) · [正式目录](https://usemagpie.ai/api/plugins/tagged)

## 2026-11-30 插件预览版更新

`0.1.1-alpha.2` 修复 Mac 更新或重启时「连接手机」可能一直停在加载中的问题。页面服务会在旧进程短暂占用端口时继续重试，等待超时的入口页提供重试按钮。源码修复为 `60446fe`。GitHub 发现条目从独立分发仓库的默认分支清单读取版本。已从该来源安装的用户可在 Magpie 的插件管理中更新。[版本清单](https://github.com/AndyChen1024/magpie-connect-phone/blob/main/package.json) · [目录生成逻辑](https://github.com/magpie-community/plugins/blob/11c919ce8e2cc372d8be1b386ad8da21ad91fa89/scripts/tagged.mjs#L89-L117)

15 项插件测试通过，其中 4 项入口页测试在旧脚本上失败。npm 打包核对了 16 个文件。Magpie `0.1.5193` 和 Bun `1.2.18` 使用隔离配置，安装候选包后模拟端口占用 4.5 秒，入口页和 Web 页面代理均返回 HTTP 200，配对区与设备列表可见。此次复测覆盖本地页面服务，手机实机扫码及目录刷新另行验证。

## 推荐目录

Magpie `0.1.5141` 的 GitHub 发现缓存已记录 `github:AndyChen1024/magpie-connect-phone`，分类是 `page`，当时版本为 `0.1.1-alpha.1`。GitHub Topic 发现的条目会显示「未审核」。同日核对的正式推荐目录和本机推荐目录缓存均无该包。推荐目录的收录由 Magpie 维护者处理。[Magpie 发布与上架说明](https://usemagpie.ai/docs/zh/plugins#publish) · [推荐目录](https://github.com/magpie-community/plugins/blob/main/registry.json)

沿用独立发布仓库，按官方文档准备 npm 包和第三方推荐条目。npm 清单的 `repository` 指向插件发布仓库，使 Magpie 能把 npm 包与同一个 GitHub 来源关联起来。公开 npm 包可用后，请上游维护者评审以下 `registry.json` 条目。自有仓库发行继续使用原包名，并省略 `community`。[插件清单](../../magpie-plugin/package.json) · [打包说明](../../magpie-plugin/README.md#发布包与推荐目录)

```json
{
  "package": "magpie-connect-phone",
  "name": "连接手机",
  "kind": "page",
  "icon": "https://raw.githubusercontent.com/AndyChen1024/magpie-connect-phone/main/icon.png",
  "summary": {
    "en": "Pair Magpie Mobile with your Mac and manage authorized devices.",
    "zh": "将 Magpie 手机版与 Mac 配对，并管理已授权设备。"
  }
}
```

发布后的验收条件是 `magpie plugin add magpie-connect-phone` 可从 npm 安装，且 Magpie 刷新推荐目录后可按中文名或包名搜索到该条目。正式目录索引刷新后，再核对同包名的 GitHub 卡片是否已去重。npm 发布和上游收录待办。

同日基于旧基线 `1f0bc0a` 的续聊开发快照曾用 Bun `1.4.5` 核对 18 文件候选包，插件测试 35 项通过、1 项跳过。隔离 Magpie `0.1.5141` 的 Web 页面代理能加载解包候选及 GitHub 安装副本，推荐条目通过本地替代目录验证。该轮未复现桌面 WebView 的加载问题。
