# Apollo / Guga Music 更新日志

历史安装包见 [GitHub Releases](https://github.com/tsingmuchoy/guga-music/releases)。这里记录改了什么、主要入口和怎么验证，方便下次接手。

## 未发布

- 新改动先记录在这里，正式发布后归入相应版本，并补上 Release、PR、验证结果及未覆盖项。

## [v1.55.0](https://github.com/tsingmuchoy/guga-music/releases/tag/v1.55.0) · 2026-12-27

### 播放与歌单
- 播放页顶部增加「播放工具」。随机模式整轮洗牌，上一首按实际收听历史回退。长按歌曲可以插播、编辑歌曲信息或选择分 P。
- 新增定时关闭、下一首预加载、智能歌单、年度概览、横屏控制、均衡器与动态压缩。音效支持取决于设备。
- 非计费网络下的 AAC 连播可选无缝衔接或 2 秒、5 秒交叉淡化。默认关闭，需启用预加载。其他格式走原播放流程。
- 收藏夹分批加载，点击页码可搜索。增加视频评论和专辑匹配。

### 歌词与个人数据
- 长按歌词可微调单行时间、保存和切换版本、制作分享卡片。候选歌词可点行试听当前音频。新增桌面歌词组件。
- 播放工具内可导出和合并歌单、历史、统计、歌词校准、队列和设置。备份是明文 JSON，不含登录凭证，请妥善保管。

### 验证范围
- [PR #25](https://github.com/tsingmuchoy/guga-music/pull/25) · [Android 8.1 / 13 主分支回归](https://github.com/tsingmuchoy/guga-music/actions/runs/51988768461)
- 实机连续播放、在线接口、备份迁移和 OriginOS 专用组件仍待更多验证。

- [正式包构建](https://github.com/tsingmuchoy/guga-music/actions/runs/51988994465)使用版本代码 178。[发布校验](https://github.com/tsingmuchoy/guga-music/actions/runs/51990270341)确认 APK 证书与 v1.54.17 一致。
- APK SHA-256 `4eb884a7681c696fdf6d90a66036aef07f67dac106833c18c04d040207f16f58`。

## [v1.54.17](https://github.com/tsingmuchoy/guga-music/releases/tag/v1.54.17) · 2026-12-18

- 纳入 [MCfywb 的 PR #23](https://github.com/tsingmuchoy/guga-music/pull/23)：新版原子随身听接入、前台服务和音频焦点生命周期、导入和更新下载改进。新版音源可在「原子随身听 → 全部应用 → Apollo」中启用。
- 原子随身听点歌同时验证队列位置与 BVID，拒绝旧列表误播；列表、当前曲目和歌词共用同一标识。入口：[VivoMusicBrowserService.java](src/java/com/guga/music/VivoMusicBrowserService.java)、[PlayerService.java](src/java/com/guga/music/PlayerService.java)。
- 回归入口：[GlassRegressionTest.java](tests/android/GlassRegressionTest.java) 中的 `testVivoQueueIdentity`，覆盖换队列、旧序号、刷新后点播和 CID 补齐；Android 测试只在 CI 或明确选定的空白模拟器上运行。普通 Android 模拟器不覆盖 vivo 专有小部件，不宣称本次已在用户手机验证。

## [v1.54.16](https://github.com/tsingmuchoy/guga-music/releases/tag/v1.54.16) · 2026-12-12

- 全屏播放器：播放模式图标与短标签排在同一行，上一首和下一首对称靠近中央，主播放键仍居中。没有改封面、背景、歌词和玻璃渲染。
- 接手入口：[PlayerActivity.java](src/java/com/guga/music/PlayerActivity.java)、[activity_player.xml](src/res/layout/activity_player.xml)、[PR #22](https://github.com/tsingmuchoy/guga-music/pull/22)。
- 验证：[Android API 27 / 33 CI](https://github.com/tsingmuchoy/guga-music/actions/runs/48976249374) 通过；未覆盖实体机实测。

## [v1.54.15](https://github.com/tsingmuchoy/guga-music/releases/tag/v1.54.15) · 2026-12-12

- 底栏矢量图标统一为 24dp，迷你播放器按钮保留 48dp 触控区。歌词手动匹配、时间偏移和换源独立成行；不改已保存的匹配及偏移。
- 接手入口：[activity_main.xml](src/res/layout/activity_main.xml)、[activity_lyrics.xml](src/res/layout/activity_lyrics.xml)、[LyricsActivity.java](src/java/com/guga/music/LyricsActivity.java)、[PR #21](https://github.com/tsingmuchoy/guga-music/pull/21)。
- 验证：[Android API 27 / 33 CI](https://github.com/tsingmuchoy/guga-music/actions/runs/48975460575) 通过。

## [v1.54.14](https://github.com/tsingmuchoy/guga-music/releases/tag/v1.54.14) · 2026-12-12

- 液态玻璃改用共用的圆角透镜：按弧面从背景取样，RGB 分开采样模拟色散，不使用固定彩色描边，也不扭曲前景文字或触控区。
- 设置 → 主题配色 → 玻璃通透度可实时调节并记住偏好。Android 13 / API 33 及以上使用光学效果，Android 8.1–12 使用兼容样式。
- 接手入口：[GlassOptics.java](src/java/com/guga/music/GlassOptics.java)、[LiquidGlassLens.java](src/java/com/guga/music/LiquidGlassLens.java)、[GlassLensDelegate.java](src/java/com/guga/music/GlassLensDelegate.java)、[ThemeSettingsActivity.java](src/java/com/guga/music/ThemeSettingsActivity.java)、[光学说明](docs/glass-optics.md)、[PR #20](https://github.com/tsingmuchoy/guga-music/pull/20)。
- 验证：[Android API 27 / 33 CI](https://github.com/tsingmuchoy/guga-music/actions/runs/48973854222) 通过；实体机上浅色、深色封面滚动时的观感需要单独检查。

## 接手与验证

- 构建入口是 [build.sh](build.sh)。例如，复现 v1.54.16 时，在对应标签下配置 JDK 17 的 `JAVA_HOME` 和 Android SDK 的 `ANDROID_SDK`，执行 `PLAT_VER=36 BT_VER=37.0.0 bash build.sh 176 1.54.16`。这只是构建，不会发版。
- 播放器布局和玻璃回归见 [GlassRegressionTest.java](tests/android/GlassRegressionTest.java)；API 27/33 环境及步骤见 [Android CI](.github/workflows/android-checks.yml)。
- 改歌词或播放时，检查已有的手动歌词匹配、时间偏移和本地数据未被重置。正式 APK 验证与上一版签名一致；GitHub 正式发布、应用内查更新、实体机体验分别记录，不把其中一项当作另一项已通过。
