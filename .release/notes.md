### 改动
- 整合 MCfywb 的 [#23](https://github.com/tsingmuchoy/guga-music/pull/23)：适配 OriginOS 7 新版原子随身听，调整后台播放与音频焦点，并改善歌单导入和更新下载处理。
- [#24](https://github.com/tsingmuchoy/guga-music/pull/24) 补上旧列表点歌保护。若小部件仍显示换歌单前的列表，下拉刷新再点歌。
- 新版原子随身听可通过「全部应用 → Apollo → 在原子随身听显示」启用。

### 验证
- [Android 8.1 / 13 回归](https://github.com/tsingmuchoy/guga-music/actions/runs/50218037917)，包括旧列表拒绝误播与现有歌词回归。
- Android 17 / OriginOS 7 的小部件交互未在用户手机上验证。
- APK 签名与 v1.54.16 一致，可覆盖更新。SHA-256: `4d140a79163a619e3fc18647b468b46f701e61169450b291819b4eebfc296866`
