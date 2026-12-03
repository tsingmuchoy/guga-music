# ADB / Shizuku 使用指南（vivo 原子随身听应用列表）

本手册讲两件事：如何用 **ADB**（电脑连手机）或 **Shizuku**（手机上直接给 shell 权限）
执行 shell 命令，以及如何用本仓库的 `tools/vivo-whitelist.py` 把本应用
（`com.guga.music`）追加进 vivo 原子随身听（`com.vivo.musicwidgetmix`）的应用列表。

只想快速搞定 → 直接看 [四、一键脚本](#四一键脚本toolswithvivowhitelistpy)。

---

## 一、背景：为什么要 shell 权限

脚本做的事（对齐蓝河工具箱 7.4「原子随身听Max」）：读写小部件的应用列表设置——

```
Settings.System["musicwidget_list_pkg_type_key"] = ["包名1","包名2",...]   # JSON 包名字符串数组
```

- 普通 App 没有系统签名、没有 root，**无权写入** `Settings.System`。
- `adb shell` 与 Shizuku 都以 **shell 身份（uid 2000）** 运行，具备写入权限。
- 所以拿到 shell 权限（adb 或 Shizuku）即可，**不需要 root**。

> ⚠️ **只能追加，不能覆盖**：写入前必须先读当前值、把本应用 append 到末尾。
> 只写自己一个会让 QQ音乐 / 网易云 / 波点音乐等从列表消失。脚本已实现「读 → 去重追加 → 写回」。

> 历史背景：早期脚本写的是 `Settings.Secure["music_app_white_list"]`（带 isCooperate
> 的 JSON 对象数组，小部件准入判定读它）。现脚本按蓝河改为只写上面的 System key，
> 两者是不同的 key。若小部件仍不绑定本应用，见 `docs/vivo-protocol.md` 的待验证说明。

---

## 二、ADB 的安装与连接

ADB（Android Debug Bridge）是 Android SDK 的 `platform-tools` 组件。

### 2.1 安装

- **方式 A（推荐，零环境变量）**：直接用已装 SDK 的 `platform-tools/adb`。
  - Windows 常见：`%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`
  - macOS/Linux：`~/Android/Sdk/platform-tools/adb`
- **方式 B**：单独下载 [SDK Platform Tools](https://developer.android.com/tools/releases/platform-tools) 解压，无需安装、无需配 PATH。
- 验证：`adb version` 应输出版本号。

Windows 提示「adb 不是内部或外部命令」时，把 `platform-tools` 加进 PATH，
或用脚本的 `ADB` 环境变量指定全路径（见 4.1）。

### 2.2 手机开启开发者选项与 USB 调试

1. 设置 → 关于手机 → 连续点「版本号」7 次，提示进入开发者模式。
2. 系统 / 更多设置 → 开发者选项 → 打开 **USB 调试**；Android 11+ 再开 **无线调试**。

### 2.3 连接

**USB 有线（最稳）**：数据线连接，通知栏选「文件传输」或「仅充电」，
首次弹窗点「一律允许」。`adb devices` 出现 `device` 即成功。

**无线调试（Android 11+，免插线）**：
1. 开发者选项 → 无线调试 → 打开，进入详情看「IP 地址和端口」。
2. 首次配对（用配对码那条端口）：`adb pair 192.168.1.x:端口`，输入 6 位配对码。
3. 连接（用主界面那条端口）：`adb connect 192.168.1.x:端口`。
4. `adb devices` 出现 `device` 即成功。

> 手机 Wi-Fi 断开 / 重启后无线调试端口会变，需重新 `adb connect`；配对信息一般只配对一次。

---

## 三、Shizuku 的安装与激活（可选，手机端执行用）

Shizuku（[GitHub: RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku)）把 shell 权限
通过本地 socket 提供给其它 App，让你在手机上（如 Termux）就能执行 `settings` 命令，不必连电脑。

- 安装：酷安 / Google Play / GitHub Releases 搜索 Shizuku；需 Android 6.0+。
- 激活（Android 11+ 推荐）：开发者选项开「无线调试」→ Shizuku 选「通过无线调试启动」→ 按引导完成。
- 验证：终端里 `whoami` 输出 `shell`、`id` 显示 `uid=2000(shell)` 即正常。

> 本仓库脚本走 adb，不需要 Shizuku；Shizuku 的价值是让你在手机本地做等价操作（见 [五](#五手动方式不用脚本)）。

---

## 四、一键脚本（tools/vivo-whitelist.py）

脚本自动完成：备份原值 → 重启小部件 → 读当前名单 → 追加本应用 → 写入 → 回读验证。

### 4.1 前置

- `adb` 在 PATH，或用 `ADB=/路径/adb` 指定；
- 已连上手机（`adb devices` 见 `device`）；
- `python` / `python3` 可用。

Windows 建议用 Git Bash 或 PowerShell 在仓库根目录执行：

```bash
python tools/vivo-whitelist.py
# adb 不在 PATH 时：
ADB=/c/Users/你/.../platform-tools/adb.exe python tools/vivo-whitelist.py
```

### 4.2 用法

```bash
python tools/vivo-whitelist.py            # 追加 com.guga.music 到名单，重启小部件
python tools/vivo-whitelist.py --status   # 查看当前名单与本地备份（只读）
python tools/vivo-whitelist.py --restore  # 写回备份原值，重启小部件，删备份文件
PKG=com.example.app python tools/vivo-whitelist.py   # 给别的包名用
```

### 4.3 脚本做了什么（透明说明）

行为逆向自蓝河工具箱 7.4「原子随身听Max」（`defpackage.pi1` case0）：

1. `settings get system musicwidget_list_pkg_type_key` 读当前 JSON 包名数组（null/空按空处理）。
2. 首次写入前把原值备份到 `tools/.vivo-musicwidget-list.bak`（已被 `.gitignore` 忽略），后续不再覆盖。
3. **先重启小部件**（`am force-stop` + `am start` FlipActivity）——真机实测：若写入后再重启，
   小部件退出时会把该 key 复位成默认值，刚写的包名会被清掉。先重启再写入，值才稳定保留。
4. 重启后重新读一次当前值（重启可能改写了它），反序列化为数组，把本应用 `contains` 去重后 append 到末尾。
5. `settings put system musicwidget_list_pkg_type_key '<新JSON>'` 写回。
6. 回读确认本应用在名单中。

安全处理：包名用正则卡死字符集（防命令注入）；JSON 含单引号则拒写；
写入命令用单引号包裹整个 JSON 交给设备端 shell（JSON 内无单引号故安全）。

### 4.4 跑完之后

- 当前进程不会立即重读名单，要等小部件下次自然重启才生效——与蓝河
  「重启后需要重新设置，需锁定后台」提示一致。
- 验证服务是否被发现：`adb shell dumpsys activity services com.guga.music | grep VivoMusicBrowserService`
- 业务验证：放一首歌 → 打开原子随身听 → 设置 → 播放诊断看协作状态。

---

## 五、手动方式（不用脚本）

适合没有电脑、只用 Shizuku + Termux 的场景，或想理解底层原理。
以下步骤与脚本逻辑一致。

### 5.1 查看当前名单

```bash
adb shell settings get system musicwidget_list_pkg_type_key   # adb
settings get system musicwidget_list_pkg_type_key             # Shizuku/Termux
```

值形如 `["com.tencent.qqmusic","com.netease.cloudmusic",...]`，纯包名字符串数组。

### 5.2 构造新名单

规则：读当前数组 → 把 `com.guga.music` 按 `contains` 去重后 append 到末尾 → 序列化回 JSON。
不要只写自己一个。

### 5.3 写入（顺序关键）

```bash
# ① 备份原值（可选）
adb shell settings get system musicwidget_list_pkg_type_key > backup.txt

# ② 先重启小部件（写入后再重启会被复位）
adb shell am force-stop com.vivo.musicwidgetmix
adb shell am start -n com.vivo.musicwidgetmix/com.vivo.musicwidgetmix.activity.FlipActivity

# ③ 再写入：整条命令交给设备端 sh，单引号包住 JSON（JSON 内无单引号）
adb shell "settings put system musicwidget_list_pkg_type_key '[\"com.tencent.qqmusic\",\"com.netease.cloudmusic\",\"com.guga.music\"]'"

# Shizuku/Termux 等价写法（无 adb shell 前缀）
settings put system musicwidget_list_pkg_type_key '["com.tencent.qqmusic","com.netease.cloudmusic","com.guga.music"]'
```

> ⚠️ 别用双引号直接包 JSON 传给 `adb shell`——设备端 shell 会二次解析把值写坏（实测写成 `d`）。
> 上面的写法是 adb 侧单引号包裹、JSON 内双引号转义，实测可用。

### 5.4 验证

```bash
adb shell settings get system musicwidget_list_pkg_type_key    # 应看到 "com.guga.music"
adb shell dumpsys activity services com.guga.music | grep VivoMusicBrowserService
```

---

## 六、还原与排错

### 6.1 还原

- 脚本：`python tools/vivo-whitelist.py --restore`（写回备份原值 + 重启小部件 + 删备份文件）。
- 手动彻底回退（回到系统默认，即不写这个 key）：

  ```bash
  adb shell settings delete system musicwidget_list_pkg_type_key
  adb shell am force-stop com.vivo.musicwidgetmix
  ```

### 6.2 常见问题

| 现象 | 原因 / 处理 |
| --- | --- |
| `adb devices` 看不到设备 | USB 仅充电、未授权弹窗、驱动缺失；换线/重看授权弹窗。 |
| 无线调试 `adb connect` 失败 | 端口是临时的，按手机当前详情页端口重连；换 Wi-Fi/重启后要重连。 |
| 写入后其它音乐 App 消失 | 用了覆盖式写入。立刻 `--restore` 或 `settings delete`，再用脚本追加。 |
| 写入后回读不到本应用 | 多半是「写入后又重启」导致复位；脚本已改为先重启再写入，手动操作也要按这个顺序。 |
| 值被写成 `d` 等乱七八糟 | 双引号包 JSON 传给 `adb shell` 被二次解析；改用单引号包裹整条命令。 |
| 固件升级 / 重启后又失效 | 蓝河提示名单会被复位、需锁定小部件后台；重跑脚本即可。 |
| Shizuku 显示未运行 | 重新走「通过无线调试启动」，或 adb 手动拉起。 |

---

## 七、权限与安全小结

- **不需要 root**：只用 shell（uid 2000）权限写应用列表设置，adb 与 Shizuku 都能提供。
- **可逆**：随时 `settings delete` 或脚本 `--restore` 回到系统默认。
- **会被复位**：系统/小部件重启可能覆盖该 key，属 vivo 行为，重跑脚本即可。
