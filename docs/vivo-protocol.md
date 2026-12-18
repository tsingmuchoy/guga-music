# vivo 原子随身听适配协议

> 协议结论来自对 `com.vivo.musicwidgetmix` 的静态逆向：
> 6.2.7.1（最初由 MC风月无边 整理，随 v1.51.0 采纳）与 **17.0.10.2（Android 17，2026-12-18 复核）**。
> 改协议相关代码前请先读本文件。本文档只描述**当前项目实际实现**与已确认的协议要点；未实现的能力单独列出。

## 1. 小部件如何挑控制器

小部件 APK `com.vivo.musicwidgetmix` 按**包名**挑控制器（17.0.10.2 的 `f3.a()`，与旧版一致）：

- 命中内置硬编码名单的 → 走各家专属 SDK（QQ音乐 / 网易云 / 酷狗 / 汽水 等）；
- 名单外、但声明了 `com.vivo.musicwidgetmix.support.service` action 的导出服务 →
  被 `queryIntentServices(Intent(ACTION), GET_META_DATA)` 扫到、加入
  `Settings.Secure["custom_insert_music_white_list"]`（`MainApplication.K0`）
  → 路由到**协作控制器**（`c0`，日志名 `CooperateController`），即深度协作通道；
- 其次命中 vivo 框架支持名单（`framework_support_list`）→ `o0`；
- 其余 → 通用兜底控制器（`b3`）。

本项目的接入点：

| 位置 | 作用 |
| --- | --- |
| `src/AndroidManifest.xml` 的 `.VivoMusicBrowserService` | 双 action + `exported=true` + `CATEGORY_DEFAULT`，供小部件发现 |
| `VivoMusicBrowserService` | 框架 `MediaBrowserService`：根节点、列表条目、分页、点播解析、队列刷新 |
| `PlayerService` | 会话协议：自定义 metadata、循环模式、错误回执、歌词 extras、能力帧 |

## 2. 音源准入与启用（Android 17 / 原子随身听 17.0.10.2）

从 17.0.10.2 起小部件提供「自定义音源应用」界面，用户可直接在手机上启用本应用，
**不再需要 adb / Shizuku 写入任何 settings 字符串**。旧版依赖的
`tools/vivo-whitelist.py` 与 `docs/adb-shizuku-guide.md` 已删除（需要时见 git 历史）。

操作路径（手机界面中文文案）：

> 原子随身听 → 全部应用 → Apollo → 打开「在原子随身听显示」

对应实现（17.0.10.2 反编译）：

- **应用列表**：`AllAppActivity` 用 `MusicListUtils.q(ctx)`（在线白名单且已安装）+
  `MusicListUtils.h(ctx)`（桌面有启动图标的全部应用）拼出「推荐应用 / 全部应用」；
  Apollo 有 LAUNCHER Activity，会出现在「全部应用」里。
- **开关写入**：`AppDetailActivity` 的 `show_in_player_switch` →
  `AppDetailSettingsManager.K(ctx, pkg, true)` 写
  `content://com.vivo.musicwidgetmix.settings/app/<pkg>` 的 `show_in_player=1`（并写 `touched`）。
  该 provider 为小部件私有（需 `READ/WRITE_PERMISSION`），shell 无权限直接读写。
- **默认值**：未写过时 `AppDetailSettingsManager.m()` → `h()` → `d.d0(ctx, pkg)`
  （在线白名单 `MusicListUtils.s()`）。
- **播放回调准入**（`MainApplication` 的 AudioPlayback 回调）：
  `if (zD0 || zO0)` 才把该包加入播放列表并触发 `SourceChangeEvent`，其中
  `zD0 = d.d0(ctx, pkg)`（在线白名单）、`zO0 = d.o0(ctx, pkg)`（→ `AppDetailSettingsManager.m`）。
  不满足时日志 `onCallback BLOCKED (not whitelist & showInPlayer off)`：不建控制器、不绑协作服务。

结论：`com.guga.music` 不在 vivo 在线白名单，必须由用户在上面路径打开「在原子随身听显示」；
`support.service` 声明只负责在准入通过后把控制器路由到 `c0`。
`Settings.System["musicwidget_list_pkg_type_key"]` 是「收藏/常用音源列表」（由小部件 UI 自己维护），
**不是准入条件**；且 `MusicListUtils.n()` 会用 `show_in_player` 过滤该列表。

> 真机现状（2026-12-18，vivo V2339FA / Android 17 / 17.0.10.2）：
> `Settings.Secure["custom_insert_music_white_list"]` 已包含 `com.guga.music`（服务被扫到）；
> `musicwidget_list_pkg_type_key` 不含本应用；`show_in_player` 需按上面路径在手机上开启。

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
- **条目字段**：当前队列的 mediaId = `<列表id>:<序号>~<BVID>`，title = 曲名，subtitle = 歌手；最后一条的
  description extras 带 `vivomusicmix_key_has_more`(boolean) / `vivomusicmix_key_media_page`(int)。
  17.0.10.2 的 `c0$c.b()` 取的是 `MediaDescriptionCompat.q()`（title）与 `p()`（subtitle）——
  已核对 support 库字段映射（`q()=f517b=title`，`p()=f518c=subtitle`），项目的 `setTitle`/`setSubtitle` 正确。
  extras 里的 page 被 c0 记作 `pageNext`（`musicList.setPageIndex(i10)`），语义是**下一页页码**，
  项目回 `page + 1`（小部件 UI 自己用 `mCurrentPage++` 推进，不读这个值，但协议上回下一页才自洽）。
  当前项目只在「正在播放」返回真实条目，收藏/本地返回空列表（数据层隐藏内容，但保留 Tab 图标避免置灰）。
- **点播**：`playFromMediaId(mediaId, extras)`（对应平台 `MediaSession.Callback.onPlayFromMediaId`），
  extras 里 `vivomusicmix_key_list` 指明来源列表；`VivoMusicBrowserService.playMediaId()`
  在当前队列内核对列表、序号和 BVID。换队列后仍显示旧列表时拒绝过期点播；在小部件下拉刷新后点播。
- **循环模式**：小部件 `c0.N()` 点一下按 `1→2→3→1` 切换，经
  `sendCustomAction("vivomusicmix.media.action.PLAY_MODE", bundle)` 下发，
  bundle 以 **int** 放 `vivomusicmix.media.metadata.LOOP_MODE`（1 顺序 / 2 单曲 / 3 随机）。
  本项目内部 0/1/2，故 **+1 换算**；`onCustomAction` 读同一 key 的 int 后 `setMode(mode - 1)`。
  反向（App→小部件）：`publishMetadata()` 以 **long** 写同名 key，`setMode()` 后重发 metadata
  触发 `c0.m0()`（用 `MediaMetadataCompat.n()` = `getLong` 读取）→ `LoopModeChangeEvent`。
  注意方向：平台 `MediaSession.Callback` **没有** `onSessionEvent`（只有 `MediaController.Callback` 有），
  请求侧一律 `onCustomAction`；回执侧（App→小部件）才用 `MediaSession.sendSessionEvent`。
- **能力位** `vivomusicmix.media.metadata.support_event`：取值见第 4 节。本项目取 **2463**，
  保住循环按钮 / 歌词行 / 当前列表图标，清掉喜欢（64）与收藏/下载 Tab 位（512/1024）。
- **当前曲目 mediaId**：`publishMetadata` 写 `MediaMetadata.METADATA_KEY_MEDIA_ID =
  vivomusicmix_current_list:<序号>~<BVID>`，与列表项 mediaId 同口径——小部件靠它对比
  `song.getMusicId()` 与当前曲目，决定列表高亮与歌词归属。
- **错误回执**：平台 `MediaBrowserService.Result` 无 `sendError`，改用会话事件
  `vivomusicmix.session.event.error`，bundle 带 `key_action` + `error_code`（505=未登录，201=其它）；
  小部件 `c0$b.j()` 先比对 event 名再从 bundle 取 `key_action` 分发。17.0.10.2 的 `c0.n0()`
  只识别 `vivomusicmix.media.action.PLAY_MODE` / `FAVORITE` / `GET_LIST` 三种。
- **平台 `MediaMetadata` 允许自定义 key**（只对系统已知 key 做类型校验），vivo 私有字段可直接 put。
- **列表刷新（17.0.10.2 修订）**：框架只在订阅那一刻回调一次 `onLoadChildren`，但**不能随意
  `notifyChildrenChanged`**：`c0` 每翻一页/每次下拉刷新都会用新的回调 token 再 subscribe 一次，
  平台 `MediaBrowserService` 的订阅表只增不减（c0 从不 unsubscribe），且 `notifyChildrenChanged`
  的 options 匹配（`MediaBrowserUtils.hasDuplicatedItems`）只比标准 key（EXTRA_MEDIA_ID/START_TIME，
  都是空值），所以广播一次 = 所有历史页订阅各自按自己的页码回调一遍：c0 对 page==0 会清空列表缓存、
  page>0 会追加，顺序无保证 → 缓存/UI 列表重复，按索引点歌错位甚至越界；UI 还会把每页 `addAll` 多次。
  现在：切歌（`fireTrack`）不再广播；`VivoMusicBrowserService.onQueueChanged()` 只在
  「仅 1 次加载请求、尚未下发过内容、队列非空、尚未广播过」的窗口广播一次（`loadCalls`/`deliveredAny`/`notifySent`）。
  冷启动首屏不再依赖广播：`onLoadChildren` 在 `PlayerService.get()==null` 时同步读
  `player_state` 存档（`loadSavedQueue()`）返回列表，同时后台只起普通 Service 尝试拉起播放服务
  （`ensureStarted` 在 API 37 不再调用 `startForegroundService`，避免 FGS 限制/5 秒崩溃）。
- `onGetRoot` 的 `BrowserRoot` extras **不被读取**（`c0.onConnected()` 只取 session token）。
- `sendSessionEvent` 在本协议里只用于错误回执；正常模式同步靠 `onMetadataChanged`。

## 4. 能力位（support_event）——按 17.0.10.2 校准

17.0.10.2 的 `MusicData.EventType` 定义（`h1.c(x, bit)` 即 `(x & bit) == bit`）：

| 位 | 值 | 含义 |
| --- | --- | --- |
| PLAY_CONTROL | 1 | 播放/暂停/上下首 |
| MUSIC_INFO | 2 | 曲名/歌手信息 |
| MUSIC_IMAGE | 4 | 封面 |
| MUSIC_LRC | 8 | 歌词行（`h1.f(pkg)` 控制 `MusicPlayPanel.mLrcTv` 显隐） |
| SEEK_POSITION | 16 | 拖动进度 |
| MUSIC_TAG | 32 | 音质/标签 |
| FAVORITE | 64 | 喜欢按钮（`MusicControlPanelView.isFavoriteEnable()`、`o8.k1.s0()` 的 favorite 位） |
| LOOP_MODE | 128 | 循环模式按钮 |
| LIST_CURRENT | 256 | 当前播放列表图标 |
| LIST_FAVORITE | 512 | 收藏列表图标 + Tab 栏显示条件之一 |
| LIST_LOCAL | 1024 | 本地列表图标 + Tab 栏显示条件之一 |
| PLAY_INDEX | 2048 | 播放序号 |
| PRE_DISABLE / NEXT_DISABLE | 4096 / 8192 | 上/下一首禁用态 |

`MusicListTabView.I()` / `FlipMusicListTabView`：`if (c(512) || c(1024))` 显示完整 Tab 栏，
否则隐藏 Tab、ViewPager 只留「正在播放」。对不在硬编码名单里的包名，`h1.a(pkg)` 走 default
返回我们发布的 support_event。

**本项目取 `2463`（0x99F = 1|2|4|8|16|128|256|2048）**：

- 含 128/256/2048 → 循环按钮、当前列表、序号可用；
- 含 8 → 面板歌词行显示；
- **不含 64** → 喜欢按钮置灰：本项目无收藏能力，且 API 36+ 的 `onSetRating` 参数类型变化未覆写，
  旧值 2527 含 64 会出现「点了没反应」的喜欢按钮（2527 是照抄网易云高版本硬编码）；
- 不含 512/1024 → 隐藏收藏/下载 Tab（数据层也返回空列表）。

## 5. 歌词透传（已实现）

小部件协作控制器 `c0` 覆写 `MediaControllerCompat.Callback.onExtrasChanged(Bundle)`，
读我们 MediaSession 的 extras，命中 action 就交给它自己的 LRC 解析器（`lrc/e.java`，
支持 `[mm:ss.xx]` 两位百分秒，项目 `Lyrics.toLrc` 输出同格式）：

| key | 值 | 说明 |
| --- | --- | --- |
| `vivomusicmix.meida.extra.key.action` | `vivomusicmix.extra.lrc_change` | vivo 官方拼作 `meida` |
| `vivomusicmix.extra.key.lyric` | `[00:12.34]第一行\n...` | 标准 LRC 全文，2 位百分秒 |
| `vivomusicmix.extra.key.meidia_id` | 与 metadata MEDIA_ID 同口径 | 官方拼作 `meidia` |

17.0.10.2 的 `c0$b.c(Bundle)` 读取上述三个 key，派发 `LrcUpdateEvent(lyric, musicId)`；
`LrcUpdateEvent` 的 musicId 必须与当前 metadata 的 `MEDIA_ID` 一致才交给面板显示。
项目实现位于 `PlayerService`（`loadVivoLyrics` / `setVivoLyrics` / `publishVivoLyrics` /
`tickVivoLyrics` / `republishVivoLyrics`）：

- 走 `MediaSession.setExtras(Bundle)`；每秒 `tickVivoLyrics` 只在新行变化时下发，帧序号
  `vivomusicmix.extra.key.seq` 每次递增（框架只在 Bundle 内容有差异时才回调 `onExtrasChanged`）；
- 项目额外写的 `current_lyric` / `current_index` / `seq` 17.0.10.2 已不读取（无害）；
- 小部件连接时 `c0.q0()` 会尝试从 metadata 的 description extras 同步歌词，但 support 库
  `MediaMetadataCompat.g()` 只把 `BT_FOLDER_TYPE` / `DOWNLOAD_STATUS` 复制进 description extras，
  故这条「连接瞬间同步」路径无法喂数据；本项目改为在 `onGetRoot` 里 `republishVivoLyrics()`
  补推，之后由 `onExtrasChanged` 持续接收（实测面板会在下一行变化时显示歌词）。

显示位置：带歌词的 `layout_island_music` / `music_card_layout_lrc` 分别服务**系统状态栏原子岛**
与**桌面小组件展开面板 / 锁屏卡片**；折叠态卡片不显示歌词，属 vivo 设计。

## 6. 现状与边界

**已实现**：小部件发现与准入（用户界面开启）、传输控制（播/停/上下曲/进度/seek）、
正在播放列表（收藏/本地返回空）、点播、循环模式双向同步、队列变化（受限）`notifyChildrenChanged`、
能力帧首发、当前曲目高亮、错误回执（505 未登录）、歌词透传、
通知中心原子随身听接管时自动隐藏本应用媒体通知（见第 7 节）。

**未实现**：
- 喜欢/收藏动作（`onSetRating` 在 API 36+ 参数类型变化，刻意不覆写，能力位 64 已清）；
- 投屏（`cast_state` 恒为 0）；
- 本地收藏与歌单同步（`onCustomAction` 只认 PLAY_MODE，其余忽略，不会假装成功）；
- 收藏/本地列表内容（返回空列表，Tab 隐藏）。

**Android 17 后台音频强化注意事项（2026-12-18）**：
- 从 App 内点播（应用可见）→ `PlayerService.enterForeground()` 以 `mediaPlayback` FGS 启动并申请焦点，
  正常出声；播放/暂停/结束会按官方建议进入/退出前台。
- 从小部件/锁屏的播放请求（App 在后台、没有可见 Activity）可能因 while-in-use 限制被系统拒绝进入前台
  或拒绝音频焦点：此时 `PlayerService` 会记录诊断并提示「请打开 Apollo 后再试」，而不是继续显示假播放态。
  该路径是否能被系统判定为用户触发，需真机实测确认。

**暴露面**：与标准媒体浏览器服务一致——可浏览歌单标题、可控制播放；不暴露文件、账号凭证等。

**验证状态**：
- 军师在 vivo V2339FA / Android 16 / 原子随身听 6.2.7.1 上实测绑定成功；
- 2026-12-18 在 V2339FA / Android 17 / 原子随身听 17.0.10.2 上重新提取 APK 逆向复核：
  `support.service` 被发现、`custom_insert_music_white_list` 含 `com.guga.music`，协议 key 与
  `c0` 消费点一致；设备上 `show_in_player` 尚未在界面开启，小部件尚未绑定本应用（需按第 2 节操作后复测）。
- 2026-12-18 再次在真机（OriginOS / Android 17，Apollo 1.54.16）验证：播放时下拉通知中心，
  顶部出现 vivo 原子随身听卡片（歌名/封面/进度/按钮正常，说明列表、元数据、传输控制链路工作），
  下方“通知中心”列表里 **Apollo 自己的 MediaStyle 通知仍然重复显示**——这就是第 7 节要解决的现状。

## 7. 通知中心原子随身听接管时隐藏本应用通知（2026-12-18）

### 7.1 系统是怎么决定“隐藏媒体通知”的（为什么没自动隐藏 Apollo）

`SystemUI` 的 `MediaCoordinator`（`statusbar/notification/collection/coordinator/MediaCoordinator.java`）
注册了一个 `NotifFilter`，把媒体通知从通知列表里过滤掉（即 vivo 文案说的“同时隐藏三方应用的媒体通知”），
条件全部满足才生效：

1. `QuickSettingsUtils.isSupportQsMixMusic(ctx)`；
2. 国内版：`VivoNotiSettingDBUtils.mEnableDisplayMusic == true`，即
   `Settings.Secure["vivo_widget_music_notification_center_switch"] == 1`；
3. 通知是媒体通知（`MediaDataManager.isMediaNotification(sbn)` 或 `entry.mIsMedia`）；
4. 国内版：`VivoNotiMixMusicController.inMixMusicWhitelist(userId, pkg)` 为 true —— 名单 `supportPkgList`
   由通知中心插件 `VivoMusicMixCard`（`CCMUiPlugin` → `WhitelistManager.getMusicWhitelist()`）通过
   `onMixMusicInterfaceExtension(module=NOTIFICATION, reason=100, bundle{support_packages})` 下发。

**关键**：`WhitelistManager.musicWhitelist` 是硬编码列表（QQ/网易云/酷狗/汽水/B 站/微信…），
**不含 `com.guga.music`**，App 也无法通过任何设置/接口把自己加进去。所以 Apollo 的 FGS 媒体通知永远不会被
系统过滤 → 需要应用自己隐藏（第 7.2）。

### 7.2 应用侧检测与隐藏（`PlayerService`）

**检测**（`hideNotificationForNotiCenter()`）：
- `Settings.Secure["vivo_widget_music_notification_center_switch"] == 1`（通知中心显示原子随身听开关）；
- 且音源指向本应用：`Settings.Secure["MusicWidgetMix_MusicSource"] == packageName`
  或 `Settings.System["music_widget_mix_play_pkg_key"] == packageName`。
- 注册 `ContentObserver` 监听这三个 key，播放中开关/音源变化时即时切换通知样式。

**隐藏方式**：Android 14+ 前台服务通知无法由 App 取消——设备 NMS（`NotificationManagerService` 反编译）
的 `cancelNotificationWithTag` 对非系统调用带 `mustNotHaveFlags = 623680`（含 `FLAG_FOREGROUND_SERVICE`），
`CancelNotificationRunnable` 遇到 `mFlagChecker` 失败后看 vivo 特判
`VivoNotificationManagerServiceImpl.isSpeciallyAllowCancel(reason, uid)`——**只在
`reason == 2 && isUidSystemUI(uid)` 时放行**，App 的 `nm.cancel()`（reason=8）一律被拦截。
因此项目采用「把 FGS 通知降到最低存在感」：

- 新建渠道 `player_silent`（`IMPORTANCE_MIN`，无角标、无震动、无声音、锁屏隐藏）；
- `buildHiddenNotification()`：仅小图标 + contentIntent + deleteIntent + ongoing，**不带 MediaStyle /
  歌名 / 操作按钮 / 大图**，通知栏只折叠为一条静默小行（不进状态栏）；
- 播放中检测到接管 → `startForegroundCompat(hidden)` 切换；不再接管 → `startForegroundCompat(媒体通知)` 恢复；
- 暂停/失焦退出前台时若处于接管态改用 `STOP_FOREGROUND_REMOVE`（控制面由原子随身听/锁屏媒体卡片承担）；
- 静默占位被用户划掉（`repost`）时标记 `hiddenDismissed`，本轮前台阶段不再回贴；
- 原子随身听卡片/媒体会话本身（`MediaSession`、`publishMetadata/PublishState`、歌词 extras）不受影响。

**权衡**：无法做到“零通知”（FGS 必须带通知是平台硬约束，且 vivo 的白名单机制不覆盖第三方音源）；
做到的是“不再出现与原子随身听重复的媒体卡片”，用户划掉静默占位后本轮播放期间彻底消失。
