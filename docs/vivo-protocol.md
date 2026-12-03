# vivo 原子随身听适配协议

> 协议结论来自对 `com.vivo.musicwidgetmix` 6.2.7.1 的静态逆向（jadx / dexdump / aapt），
> 最初由 MC风月无边 整理并随 v1.51.0 采纳。改协议相关代码前请先读本文件。
> 本文档只描述**当前项目实际实现**与已确认的协议要点；未实现的能力单独列出。

## 1. 小部件如何挑控制器

小部件 APK `com.vivo.musicwidgetmix` 按**包名**挑控制器：

- 命中内置硬编码名单的 → 走各家专属 SDK（QQ音乐 / 网易云等）；
- 名单外、但声明了 `com.vivo.musicwidgetmix.support.service` action 的导出服务 →
  被 `queryIntentServices(Intent(ACTION), GET_META_DATA)` 扫到、加入 `custom_insert_music_white_list`
  → 路由到**协作控制器**（内部类 `c0`，日志名 `CooperateController`），即深度协作通道；
- 其余 → 通用兜底控制器（`o0`）。

本项目的接入点：

| 位置 | 作用 |
| --- | --- |
| `src/AndroidManifest.xml` 的 `.VivoMusicBrowserService` | 双 action + `exported=true` + `CATEGORY_DEFAULT`，供小部件发现 |
| `VivoMusicBrowserService` | 框架 `MediaBrowserService`：根节点、列表条目、分页、点播解析、队列刷新 |
| `PlayerService` | 会话协议：自定义 metadata、循环模式、错误回执、能力帧 |

## 2. 应用列表（应用名单）

小部件靠 vivo 框架的 `TrackState:` 回调把「谁在放歌」转给自己，再经
`AppUtils.Z(ctx, 包名)` 判定是否为准入音源。逆向确认的判定来源：

```
名单 = Settings.Secure["music_app_white_list"]（vivo 云控下发的 JSON 对象数组）
     ∪ APK 内写死的 13 个 framework_support_list 包名
若上面为空 → 退回 s4.m0.a().d()：widget APK 内硬编码的 61 个音乐/听书 App
```

不在名单里 → 小部件收不到播放事件 → 不建控制器 → 协作服务不被绑定。
注意：声明 `support.service` 只决定「已在名单里时走 c0 还是 o0」，**不是准入本身**。

### 2.1 当前脚本行为（2026-12-04，蓝河工具箱同款）

`tools/vivo-whitelist.py` 按用户要求改为完全照搬蓝河工具箱 7.4「原子随身听Max」：

```
写 Settings.System["musicwidget_list_pkg_type_key"] = JSON 包名字符串数组
```

- 蓝河逆向（`defpackage.pi1` case0）：读该 key → JSONArray 反序列化 → 勾选包名
  `contains` 去重后 append → `settings put system` 写回；原值备份、支持恢复。
- 小部件侧（`MusicListUtils.d/e`）：`u2.K` → `Settings.System.getString()` → Gson `List<String>`；
  `u2.J0` → `Settings.System.putString()`。该 key 是**收藏/常用音乐 App 列表**，
  与上面 `AppUtils.Z` 读的 `music_app_white_list`（Secure key）是**两个不同的 key**。
- 真机实测关键点：必须**先重启小部件再写入**。写入后再 `force-stop` 会被小部件退出时
  复位名单，刚写的包名被清掉。脚本已按此顺序实现，并验证了追加/幂等/还原三条路径。

```bash
python tools/vivo-whitelist.py            # 追加包名 + 重启（自动备份原值）
python tools/vivo-whitelist.py --status   # 查看当前名单与备份（只读）
python tools/vivo-whitelist.py --restore  # 写回备份原值 + 重启
```

> ⚠️ **待验证点**：按逆向，`AppUtils.Z` 准入读的是 Secure 的 `music_app_white_list`，
> 脚本现在只写 System 的 type key。只写这个 key 是否足以让小部件绑定本应用，尚未定论。
> 若实测小部件仍不出现本应用，需补写 Secure key（见 git 历史旧版脚本）或继续逆向蓝河的准入步骤。

必须「追加」不要「覆盖」：无论写哪个 key，都要先读原值、把本应用追加到末尾，
否则 QQ音乐 / 网易云 / 波点音乐（`cn.wenyu.bodian`）等会从列表消失。

安装/连接/script 用法详见 [adb-shizuku-guide.md](adb-shizuku-guide.md)。

## 3. 必须守住的协议细节（改错就静默失效）

- **发现入口 intent-filter 必须带 `CATEGORY_DEFAULT`**：`PackageManager.queryIntentServices`
  内部加 `MATCH_DEFAULT_ONLY`，filter 没它则匹配不上，小部件根本扫不到（表现为「协作服务绑定 0 次」）。
  一并声明标准 action `android.media.browse.MediaBrowserService`：小部件 manifest 的 `<queries>`
  声明的就是它，带上后本应用对系统媒体浏览器体系同样可见。
- **会话 token 走 `setSessionToken()`**：框架 `MediaBrowser` 从 Binder 回调
  `onConnect(root, session, extras)` 取 token，**塞进 `BrowserRoot` extras 无效**；且只在连接那一刻
  下发一次，之后改不补发。`PlayerService` 在会话建立瞬间推给 `VivoMusicBrowserService.onSessionReady`。
- **根节点 id 只有三个且固定**：`vivomusicmix_current_list`（正在播放）、
  `vivomusicmix_favorite_list`（收藏）、`vivomusicmix_local_list`（本地）。小部件直接
  `subscribe(parentId, options)`，options 带 `vivomusicmix_key_media_page`（页码，0 起）。
- **条目字段**：mediaId = `<列表id>:<序号>`，title = 曲名，subtitle = 歌手；最后一条的
  description extras 带 `vivomusicmix_key_has_more`(boolean) / `vivomusicmix_key_media_page`(int)。
  当前项目只在「正在播放」返回真实条目，收藏/本地返回空列表（数据层隐藏 Tab 内容，但保留 Tab 图标避免置灰）。
- **点播**：`playFromMediaId(mediaId, extras)`，extras 里 `vivomusicmix_key_list` 指明来源列表；
  `VivoMusicBrowserService.playMediaId()` 用 mediaId 前缀 + 序号定位，并与 `key_list` 交叉校验。
- **循环模式**：小部件 `sendCustomAction` 下发 `vivomusicmix.media.action.PLAY_MODE`，
  `vivomusicmix.media.metadata.LOOP_MODE` = 1/2/3（顺序/单曲/随机）；本项目内部 0/1/2，故 **+1 换算**。
  注意方向：平台 `MediaSession.Callback` **没有** `onSessionEvent`（只有 `MediaController.Callback` 有），
  请求侧一律 `onCustomAction`；回执侧（App→小部件）才用 `MediaSession.sendSessionEvent`。
- **能力位** `vivomusicmix.media.metadata.support_event` 必须含 128/256/512/1024，
  只填基础传输 23 会让循环按钮、列表入口置灰。本项目取 **2527**（网易云高版本硬编码值），
  含 128/256 保住循环按钮与当前列表图标，清掉 512/1024 隐藏收藏/下载 Tab。详见下节。
- **当前曲目 mediaId**：`publishMetadata` 写 `MediaMetadata.METADATA_KEY_MEDIA_ID =
  vivomusicmix_current_list:<序号>`，与列表项 mediaId 同口径——小部件靠它对比
  `song.getMusicId()` 与 `d0.O0()` 来决定播放列表里哪一项高亮。
- **错误回执**：平台 `MediaBrowserService.Result` 无 `sendError`，改用会话事件
  `vivomusicmix.session.event.error`，bundle 带 `key_action` + `error_code`（505=未登录，201=其它）；
  小部件 `c0$b.j()` 先比对 event 名再从 bundle 取 `key_action` 分发。
- **平台 `MediaMetadata` 允许自定义 key**（只对系统已知 key 做类型校验），vivo 私有字段可直接 put。
- **列表刷新**：框架只在订阅那一刻回调一次 `onLoadChildren`，队列变化必须主动
  `notifyChildrenChanged(parentId)`，否则小部件首次订阅拿到的空列表会一直留着。
- `onGetRoot` 的 `BrowserRoot` extras **不被读取**（`c0.onConnected()` 只取 session token）。
- `sendSessionEvent` 在本协议里只用于错误回执；正常模式同步靠 `onMetadataChanged`。

## 4. 能力位真机逆向（2026-11-19，6.2.7.1 反汇编）

完整链路：

```
我们 MediaMetadata.getLong("...support_event")
  → c0.l0() / o.W() 写入 c3.a（supportEvents，构造器默认 0）
  → MusicWidgetMixService.I0() → getSupportEvent()
  → b1.a(包名)：本应用不在硬编码名单，走 default 分支返回 getSupportEvent()
  → e5/w0.l0() 用 b1.c(值, 位) 判按钮 enable
```

各位含义（`b1.c(x, bit)` 即 `(x & bit) == bit`）：

| 位 | 值 | 作用 |
| --- | --- | --- |
| 1\|2\|4 | 7 | 基础传输 |
| 8 | 8 | 进度/章节 |
| 16 | 16 | seek |
| 32 | 32 | 碰传 |
| 64 | 64 | 锁屏能力 |
| **128** | **128** | **循环模式按钮**（`w0.s`） |
| **256** | **256** | **列表图标 i**：`iv_list_current` |
| **512** | **512** | **列表图标 j**：`iv_list_favorite` + Tab 显示 |
| **1024** | **1024** | **列表图标 k**：`iv_list_local` + Tab 显示 |
| 2048 | 2048 | 高版本协作能力 |

> 纠正早期误判：256/512/1024 是列表图标（当前/收藏/下载），不是循环模式图标；
> 循环按钮是独立的 `iv_loop_mode`，只依赖 128，清掉 512/1024 不影响循环模式。

`MusicListTabView.I()`：`if (c(512) || c(1024))` 显示完整 Tab 栏，否则隐藏 Tab、
ViewPager 只留「正在播放」单列表。本项目取 2527 即为此效果。

## 5. 歌词透传（逆向结论已有，当前未实现）

小部件协作控制器 `c0` 覆写 `MediaControllerCompat.Callback.onExtrasChanged(Bundle)`，
读我们 MediaSession 的 extras，命中 action 就交给它自己的 LRC 解析器（`lrc/e.java`，
按 `split("\n")` 分行、时间戳 `[mm:ss.xx]`）：

| key | 值 | 说明 |
| --- | --- | --- |
| `vivomusicmix.meida.extra.key.action` | `vivomusicmix.extra.lrc_change` | vivo 官方拼作 `meida` |
| `vivomusicmix.extra.key.lyric` | `[00:12.34]第一行\n...` | 标准 LRC 全文，2 位百分秒 |
| `vivomusicmix.extra.key.meidia_id` | 与 metadata MEDIA_ID 同口径 | 官方拼作 `meidia` |

链路：`c0.onExtrasChanged` → `MusicWidgetMixService.onEvent(LrcUpdateEvent)` →
`EVENT_LRC_PATH_CHANGED`（bundle 带 `lrcPath` + `musicId`）→ `d0.L0()` 严格比对
`f17443q == f17433g` 才交给面板 → `lrcHelper.j(pkg, false, lrc, musicId)` 解析并按进度滚动。

两个静默失效的坑（若日后实现需规避）：
1. `MediaSessionRecord.setExtras()` 只在 Bundle **内容变化**时回调客户端 → 重推需带每次不同的帧序号。
2. 小部件 `onConnected()` 只注册回调、**不主动 `getExtras()`** → 连接后需补推缓存歌词。

显示位置：带歌词的 `layout_island_music` / `music_card_layout_lrc` 分别服务**系统状态栏原子岛**
（仅白名单 App）与**桌面小组件展开面板 / 锁屏卡片**；折叠态卡片不显示歌词，属 vivo 设计。

**当前状态**：本项目尚未实现歌词透传（上述代码未接入），`MediaSession.setExtras()` 未使用。

## 6. 现状与边界

**已实现**：小部件发现、传输控制（播/停/上下曲/进度）、正在播放列表（收藏/本地返回空）、
点播、循环模式、队列变化 `notifyChildrenChanged`、能力帧首发、当前曲目高亮、错误回执。

**未实现**：
- 歌词透传（`MediaSession.setExtras()`，见第 5 节）；
- 投屏（`cast_state` 恒为 0）；
- 本地收藏（`onCustomAction` 只认 PLAY_MODE，其余忽略，不会假装成功）；
- 歌单同步（`GET_LIST` 目前只在未登录时回执 505）；
- 收藏/本地列表内容（返回空列表，Tab 保留但无内容）。

**暴露面**：与标准媒体浏览器服务一致——可浏览歌单标题、可控制播放；不暴露文件、账号凭证等。

**验证状态**：军师在 vivo V2339FA / Android 16 / 原子随身听 6.2.7.1 上早期实测绑定成功
（`dumpsys activity services com.guga.music` 出现 `cp:com.vivo.musicwidgetmix CR CAPS ...`、
`Settings.Secure["MusicWidgetMix_MusicSource"]` 变为 `com.guga.music`、会话 `state=PLAYING(3)`）。
2026-12-04 对应用列表脚本做了真机验证（追加/幂等/还原通过），但改脚本后小部件是否重新绑定尚未复测。
