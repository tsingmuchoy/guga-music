#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把本应用「追加」到 vivo 原子随身听（com.vivo.musicwidgetmix）的应用列表。

【原理：对齐蓝河工具箱 7.4「原子随身听Max」的行为】
逆向蓝河（defpackage.pi1 case0）确认它的实际做法：
  1. settings get system musicwidget_list_pkg_type_key   -> JSON 包名数组
  2. 反序列化，把用户勾选的包名 append（contains 去重）
  3. settings put system musicwidget_list_pkg_type_key '<新JSON数组>'
  4. 首次写入前把系统原值备份（蓝河存 SP，这里存本地文件），支持恢复
  5. 提示：重启后需要重新设置、需锁定小部件后台

写的是 Settings.System 的 musicwidget_list_pkg_type_key（纯包名 JSON 数组），
与旧版写的 Settings.Secure["music_app_white_list"]（带 isCooperate 的 JSON 对象数组）
是两个不同的 key。按用户要求完全照搬蓝河，不再写 Secure 那个 key。

小部件侧读法（yzss_jadx 逆向）：
  MusicListUtils.d() -> u2.K() -> Settings.System.getString() -> Gson List<String>
  u2.J0()            -> Settings.System.putString()
  MusicListUtils.e() -> 读该 key 作为「收藏/常用音乐 App」列表展示。

【用法】
  python tools/vivo-whitelist.py             # 追加并重启小部件
  python tools/vivo-whitelist.py --status    # 只看当前状态
  python tools/vivo-whitelist.py --restore   # 还原到写入前的原值
  PKG=com.example.app python tools/vivo-whitelist.py

  ADB=/path/to/adb.exe python tools/vivo-whitelist.py   # adb 不在 PATH 时

【注意】
- 必须先重启再写入：真机实测写入后 force-stop 会被小部件退出时复位名单。
- 蓝河提示：重启后需要重新设置，需要锁定原子随身听后台（防止值被复位）。
- shell 权限（adb / Shizuku）即可，不需要 root。
- fail-closed：读值 adb 失败、名单 JSON 解析失败时直接退出，绝不写备份、
  绝不覆盖现有名单——读不到就当没连上手机处理，不猜空名单。
"""
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ADB = os.environ.get("ADB", "adb")
PKG = os.environ.get("PKG", "com.guga.music")
KEY = "musicwidget_list_pkg_type_key"
NS = "system"
BACKUP = HERE / ".vivo-musicwidget-list.bak"
WIDGET_PKG = "com.vivo.musicwidgetmix"
FLIP_ACTIVITY = "com.vivo.musicwidgetmix/com.vivo.musicwidgetmix.activity.FlipActivity"
# PKG 会进 JSON 再拼进设备端 shell 命令，卡死包名字符集，堵住命令注入
PKG_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9_.]*$")


def fail(msg):
    print("✘ " + msg, file=sys.stderr)
    sys.exit(1)


def adb_run(*args, quiet=False):
    """用参数列表调 adb（shell=False），避免本地 shell 对 JSON 的二次解析。"""
    try:
        r = subprocess.run([ADB] + list(args), stdout=subprocess.PIPE,
                           stderr=subprocess.PIPE, universal_newlines=True)
    except FileNotFoundError:
        fail("找不到 adb：%s（用 ADB=/path/to/adb.exe 指定）" % ADB)
    if r.returncode != 0 and not quiet:
        fail("adb 命令失败：%s -> %s" % (" ".join(args), r.stderr.strip()))
    return r.stdout


def get():
    """读当前系统包名列表；null/空统一返回空串。
    adb 本身失败（没连手机、未授权等）直接退出：返回 "" 会被主流程误读成
    「名单是空的」，随后写进仅含本应用的单条目名单，把别的音乐 App 全清掉。"""
    out = adb_run("shell", "settings", "get", NS, KEY)
    val = out.replace("\r", "").strip().splitlines()
    val = val[0].strip() if val else ""
    return "" if val in ("null", "") else val


def put(value):
    """写系统设置。JSON 含单引号会冲出设备端 sh 的包裹形成注入，直接拒写。"""
    if "'" in value:
        fail("名单内容含单引号，拒绝写入（防 adb shell 注入）")
    # 整条命令作为一个参数交给设备端 sh，单引号包裹 JSON（JSON 内无单引号故安全）
    adb_run("shell", "settings put %s %s '%s'" % (NS, KEY, value))


def delete():
    adb_run("shell", "settings delete %s %s" % (NS, KEY), quiet=True)


def restart_widget():
    adb_run("shell", "am force-stop " + WIDGET_PKG, quiet=True)
    time.sleep(4)
    adb_run("shell", "am start -n " + FLIP_ACTIVITY, quiet=True)


def build_list(cur, pkg):
    """读当前 JSON 数组 -> contains 去重后 append 包名 -> 序列化（与蓝河 pi1 case0 一致）。
    解析失败或不是数组时直接退出：静默 items=[] 会把现有名单整个丢掉，
    只剩本应用一个包名。"""
    items = []
    if cur and cur != "null":
        try:
            parsed = json.loads(cur)
        except Exception:
            fail("当前名单 JSON 无法解析，拒绝写入（原名单未动）：%s" % cur)
        if not isinstance(parsed, list):
            fail("当前名单不是 JSON 数组，拒绝写入（原名单未动）：%s" % cur)
        items = [str(x) for x in parsed]
    if pkg not in items:
        items.append(pkg)
    return json.dumps(items, ensure_ascii=False, separators=(",", ":"))


def main():
    if not PKG_RE.match(PKG):
        fail("PKG 只能是合法包名（字母开头，仅含字母/数字/点/下划线）：%s" % PKG)

    mode = sys.argv[1] if len(sys.argv) > 1 else ""

    if mode == "--status":
        print("包名列表 %s:%s = %s" % (NS, KEY, get() or "（空）"))
        if BACKUP.exists():
            print("本地备份 = %s" % BACKUP.read_text(encoding="utf-8"))
        else:
            print("本地备份 = （无，尚未写入过）")
        return

    if mode == "--restore":
        if BACKUP.exists():
            old = BACKUP.read_text(encoding="utf-8").strip()
            if not old or old == "null":
                delete()
            else:
                put(old)
            print("✔ 已还原：%s:%s = %s" % (NS, KEY, get()))
            BACKUP.unlink()
            restart_widget()
            print("✔ 已重启小部件（名单已还原到写入前的值）")
        else:
            # 没有备份 = 从没成功写过：无事可恢复，不重启、不报"已回到默认名单"
            print("✘ 没有备份文件 %s（尚未写入过，无需恢复）" % BACKUP, file=sys.stderr)
        return

    if mode and mode.startswith("-"):
        fail("未知参数：%s（支持 --status / --restore）" % mode)

    # 正常流程：备份 -> 重启 -> 重读 -> 追加 -> 写入 -> 验证
    cur = get()
    # 蓝河式备份：首次写入前把系统原值存下来，只备份一次。
    # get() 已 fail-closed：能到这里说明读值成功，"null" 备份只代表名单本来就是空的，
    # 不会把"没连上手机"误写成空名单备份（否则 --restore 会反手 delete 掉原名单）。
    if not BACKUP.exists():
        BACKUP.write_text(cur or "null", encoding="utf-8")
    print("▶ 当前系统包名列表：%s" % (cur or "（空）"))

    # 【顺序很关键：先重启，再写入】
    # 真机实测：写入后 force-stop 会被小部件退出时复位名单，刚写的包名被清掉。
    # 先让小部件重启完毕再写入，此时没有进程再覆盖它，值能稳定保留。
    restart_widget()
    cur = get()                      # 重启可能改写值，重读一次再追加
    new = build_list(cur, PKG)
    put(new)

    effect = get()
    print("✔ 已追加 %s 到 %s:%s" % (PKG, NS, KEY))
    print("  当前值：%s" % effect)
    if ('"%s"' % PKG) in effect:
        print("  ✔ %s 在名单中" % PKG)
    else:
        print("  ✘ %s 不在名单，请检查 shell 权限（adb/Shizuku）" % PKG)
    print()
    print("⚠ 蓝河原提示：重启后需要重新设置，需要锁定原子随身听后台（防止名单被复位）。")
    print("   注：本次已先重启再写入，值已保留；小部件当前进程要等下次自然重启才会读到它。")
    print("   验证：用 Apollo 放一首歌 → 打开原子随身听 → 设置 → 播放诊断看协作状态")


if __name__ == "__main__":
    main()
