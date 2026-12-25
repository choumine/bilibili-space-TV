# BiliSpace TV

一款专为 **Android TV / 电视盒子** 打造的哔哩哔哩（Bilibili）UP 主空间视频自动连播应用。启动后自动获取指定 Space ID 的投稿播放列表并全屏连续播放，全面适配电视遥控器方向键操作。

## 核心特性

- **开箱自动全屏播放**：默认加载 [`https://space.bilibili.com/1343321779/upload/video`](https://space.bilibili.com/1343321779/upload/video)（央视农业）播放列表并自动进入沉浸式全屏播放，播完自动连播下一集并自动分页加载更多视频。
- **自动断点续播与播放列表精准定位**：播放过程中每 3 秒自动持久化播放进度，并在退出、切后台、切换空间或网络中断时立即同步保存；下次启动自动双向定位到上次观看视频在 UP 主投稿列表中的真实位置（无论在第几页）并从中断时间点续播，上下键切视频及确认键打开播放列表均围绕当前续播位置无缝向上/向下继续翻页加载。
- **多 Space ID 管理与快速切换**：支持添加多个 Bilibili UP 主 Space ID（支持直接输入数字 ID 或粘贴完整空间链接），使用遥控器左右键像换台一样快速切换。内置遥控器 0–9 数字快捷键盘，无需依赖系统输入法。
- **免登录即播 + 扫码登录解锁高清**：
  - **未登录状态**：自动初始化 `buvid3`/`buvid4` 会话，通过媒体列表与 HTML5/DASH 接口直接播放（最高 480P–720P）。
  - **Bilibili 扫码登录**：菜单内置登录二维码，使用哔哩哔哩手机 App 扫码确认后自动保存 Cookie，解锁 **1080P / 1080P+ / 4K（大会员）DASH 高清画质** 与官方 WBI 完整空间列表，并自动断点续播升级画质。
- **硬件解码优先与线路容错**：基于 Media3 ExoPlayer，优先选择电视盒子硬件解码兼容性最好的 AVC/HEVC 轨道，主节点出错自动切换备用 CDN 节点与回退格式。

## 遥控器按键说明

| 按键 | 功能 |
| --- | --- |
| **上键 (`DPAD_UP`)** / 频道+ | 上一个视频 |
| **下键 (`DPAD_DOWN`)** / 频道- | 下一个视频 |
| **左键 (`DPAD_LEFT`)** | 切换到上一个已添加的 Bilibili Space ID |
| **右键 (`DPAD_RIGHT`)** | 切换到下一个已添加的 Bilibili Space ID |
| **确认键 (`DPAD_CENTER` / `ENTER`)** | 播放过程中弹出右侧**播放列表**供选择播放 |
| **菜单键 (`MENU`)**（兼支持 `SETTINGS`/`INFO` 及长按确认键） | 打开管理菜单：添加/删除 Space ID、Bilibili 账号扫码登录/退出 |
| **返回键 (`BACK`)** | 关闭播放列表/菜单；播放时先隐藏状态栏，2 秒内连按两次退出 |
| **播放/暂停键** | 暂停 / 继续播放 |

## 下载与安装

前往 [Releases](https://github.com/choumine/bilibili-space-TV/releases) 页面下载最新版本的 `BiliSpaceTV-v*.apk`，通过 U 盘或 ADB 安装到电视 / 电视盒子（支持 Android 5.0 及以上，API 21+）：

```bash
adb install -r BiliSpaceTV-v1.2.0.apk
```

## 本地构建

环境要求：JDK 17+、Android SDK（API 35）。

```bash
# 运行单元测试
./gradlew testDebugUnitTest

# 构建 Release APK
./gradlew assembleRelease
```

产物位于 `app/build/outputs/apk/release/app-release.apk`。
