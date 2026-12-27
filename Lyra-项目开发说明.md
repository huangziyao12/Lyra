# Lyra 项目详细开发说明

## 1. 项目定位

Lyra 是一个原生 Android 网易云音乐第三方客户端：

- 应用名：**Lyra**（原云听）
- 包名：`com.yunting.app`
- 下载目录：`Download/云听`
- 当前版本：`2.6.7`（versionCode 67）
- 语言：Kotlin
- UI：Android 平台 View / LinearLayout / ListView / 自定义 View，不使用 Compose 作为页面框架
- 播放：Media3 ExoPlayer + 系统 MediaPlayer 双内核
- 最低系统：Android 8.0（API 26）

项目不依赖 Python 后台服务，所有音乐接口、加密、指纹、文件处理都在 APK 内完成。

## 2. 快速构建

### 环境要求

- JDK 17
- Android SDK Platform 34 / Build Tools 34
- Gradle 8.9（本机路径 `/opt/android-tools/gradle-8.9/bin/gradle`）
- Android Gradle Plugin 8.5.2
- Kotlin 2.0.21

### 构建命令

```bash
cd YunTing
printf 'sdk.dir=/path/to/android-sdk\n' > local.properties
/opt/android-tools/gradle-8.9/bin/gradle :app:assembleDebug --no-daemon
```

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

### 当前 gradle.properties 注意事项

当前工程保留了开发机上的：

```properties
android.aapt2FromMavenOverride=/usr/lib/android-sdk/build-tools/debian/aapt2
```

换到其他机器时，请删除这一行或改成该机器实际的 aapt2 路径。`local.properties` 不放进源码包，需自行创建。

## 3. 目录结构

```text
YunTing/
├── README.md
├── PROJECT_GUIDE.md
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/recognize/
        │   ├── afp.js
        │   ├── afp.wasm.js
        │   └── recognize.html
        ├── java/com/yunting/app/
        │   ├── App.kt
        │   ├── MainActivity.kt
        │   ├── PlayerActivity.kt
        │   ├── PlayerController.kt
        │   ├── PlaybackService.kt
        │   ├── NeteaseApi.kt
        │   ├── Crypto.kt
        │   ├── Store.kt
        │   ├── CacheStore.kt
        │   ├── Models.kt
        │   ├── Downloads.kt
        │   ├── HifiStreamProxy.kt
        │   ├── UpdateChecker.kt
        │   ├── RecognizeActivity.kt
        │   ├── PlaylistActivity.kt
        │   ├── ArtistActivity.kt
        │   ├── AlbumActivity.kt
        │   ├── LoginActivity.kt
        │   ├── SongActions.kt
        │   ├── HistoryStore.kt
        │   ├── LikedSongs.kt
        │   ├── SoundEffects.kt
        │   ├── Images.kt
        │   ├── Ui.kt
        │   ├── Views.kt
        │   ├── AppGlassView.kt
        │   ├── GlassMenuSheet.kt
        │   ├── GlassQualitySheet.kt
        │   ├── GlassSwitch.kt
        │   ├── IconView.kt
        │   ├── LegacyTabBar.kt
        │   ├── LightTabBar.kt
        │   ├── LyricsView.kt
        │   ├── VinylView.kt
        │   ├── Mp3Converter.kt
        │   ├── SecurityVerification.kt
        │   └── Haptics.kt
        └── res/
            ├── layout / drawable / mipmap / values
            └── xml/file_paths.xml
```

## 4. 模块职责

### Activity / 页面层

- `MainActivity.kt`
  - 四个主 Tab：首页、搜索、下载、我的
  - 首页推荐、搜索、FM、我喜欢的音乐、歌单列表
  - 下载页渲染、暂停/继续、多选删除、失败重试、MP3 转换
  - 设置页：默认音质、播放内核、母带播放模式、更新安装方式、检查更新、触感等
- `PlayerActivity.kt`
  - 播放页 UI：唱片、歌词、进度、音质按钮、菜单、分享等
- `PlaylistActivity.kt`
  - 歌单详情、歌曲搜索、播放全部、继续播放、下载全部
  - 歌单收藏/取消收藏、自己歌单删除（取消和删除需两次确认）
- `ArtistActivity.kt` / `AlbumActivity.kt`
  - 歌手与专辑详情
- `RecognizeActivity.kt`
  - 麦克风录音与听歌识曲页面
- `LoginActivity.kt`
  - 网易云登录、账号信息
- `PlaybackService.kt` / `NowPlayingNotification.kt`
  - 前台播放服务和系统媒体通知

### 播放层

- `PlayerController.kt`
  - 全局单例播放控制器
  - 当前队列、下标、进度、播放模式、音质、Session 保存/恢复
  - ExoPlayer 与 MediaPlayer 的路由和错误回退
  - 下载文件优先逻辑、下一首预取、歌单进度
- `HifiStreamProxy.kt`
  - 超清母带兼容代理
  - 本地 `127.0.0.1` HTTP 服务
  - 后台下载并写本地 `.part` 文件
  - 支持 HTTP Range，供 MediaPlayer 边下边播和拖动
- `SoundEffects.kt`
  - 均衡器、低音增强、3D 环绕等系统音效

### 网络与数据层

- `NeteaseApi.kt`
  - 网易云接口封装
  - 搜索、歌单、歌手、专辑、歌词、歌曲 URL、登录、喜欢、收藏、FM、识曲等
  - 音频 URL 按音质请求：`level` + `encodeType`
- `Crypto.kt`
  - weapi 所需的 AES / RSA 加密
- `CacheStore.kt`
  - API 响应缓存与清理
- `Models.kt`
  - Song / Playlist / Profile / SongUrl / Lyrics 等数据类
  - 网易云 JSON 解析
- `Store.kt`
  - SharedPreferences 持久化
  - 登录 Cookie、音质、播放内核、母带模式、安装方式、会话进度、歌单进度等
- `HistoryStore.kt`
  - 播放历史
- `LikedSongs.kt`
  - 我喜欢的音乐同步

### 下载与文件

- `Downloads.kt`
  - DownloadManager 入队、记录、状态查询
  - 下载记录持久化
  - 已下载/进行中/失败/暂停
  - 失败记录重试
  - 下载文件优先真实路径播放
- `Mp3Converter.kt`
  - 使用 TAndroidLame 转 320kbps MP3
  - 输出到 `Download/云听/mp3`
- `HifiStreamProxy.kt`
  - 边下边播文件缓存和本地代理

### 更新

- `UpdateChecker.kt`
  - 启动时自动检查，设置页也可手动检查
  - 更新源：GitHub 公开仓库 `huangziyao12/Lyra` 的 `releases/latest`
    - API：`https://api.github.com/repos/huangziyao12/Lyra/releases/latest`（失败自动走镜像前缀重试）
    - 附件按 `Lyra-x.y.z.apk` 匹配，版本取附件名或 tag，与当前版本做 semver 比较
  - 下载前并发探测镜像（`ghproxy.net`、`gh-proxy.com`、`hk.gh-proxy.com`、`ghfast.top`、`ghproxy.cfd`）与 GitHub 直连：每源采样 256KB
  - ≥2MB 且源支持 Range 时 2MB 分段、最多 4 连接并发，持续 10 秒低于 32KB/s 或卡住 15 秒即换源续传；失败降级为单线程逐源续传
  - 下载完成按 Release 附件的 `sha256:` digest 校验（若存在），再校验 APK 包名与版本号
  - APK 保存到 `Download/云听/Lyra-x.y.z.apk`（先写 `.part`，完成后改名）
  - 已存在有效同版本 APK 则复用，不重复下载
  - 发现新版本的弹窗带更新说明与「发布页」入口
  - 系统安装器或第三方分享安装两种模式
  - 从未知来源设置页返回时自动继续安装

### UI 基础/玻璃

- `Ui.kt`
  - dp/px、圆角、卡片、按钮、文字、加载/空态等通用组件
- `AppGlassView.kt`
  - 液态玻璃兼容包装
- `GlassMenuSheet.kt` / `GlassQualitySheet.kt` / `GlassSwitch.kt`
  - 玻璃菜单、音质选择和开关
- `LegacyTabBar.kt` / `LightTabBar.kt`
  - Android 8.x 与普通设备底部导航
- `IconView.kt`
  - 内置矢量图标绘制
- `LyricsView.kt`
  - 歌词渲染和滚动
- `VinylView.kt`
  - 黑胶唱片绘制
- `Haptics.kt`
  - 触感反馈

## 5. 播放链路

### 5.1 选歌

`PlayerController.playQueue(songs, startIndex, ...)` 设置队列，调用 `load()`：

1. 保存歌曲、队列、当前下标与历史
2. 更新专辑图、歌词、通知、Session
3. 判断本地文件、已下载文件或网络音源
4. 请求 `NeteaseApi.songUrl(songId, quality)` 获取音频 URL
5. 按音质、内核、回退状态交给 ExoPlayer 或 MediaPlayer

### 5.2 音质与内核

支持的音质键：

- `standard` 标准
- `higher` 较高
- `exhigh` 极高
- `lossless` 无损
- `hires` Hi-Res
- `sky` 沉浸环绕声
- `jyeffect` 高清臻音
- `jymaster` 超清母带

默认设置是 ExoPlayer；高解析音质在 Android 8.x 上会更多使用系统 MediaPlayer。音质失败时按链降级：

```text
jymaster -> hires -> lossless -> exhigh -> higher -> standard
sky/jyeffect -> lossless
```

高保真音质在 ExoPlayer 出错时优先尝试系统 MediaPlayer；两个内核都失败才降音质。系统 MediaPlayer 使用本地代理或正式直链由母带模式决定。

### 5.3 超清母带的兼容代理

`HifiStreamProxy` 解决的问题：安卓 8.1 的系统 MediaPlayer 直接播放网易云高解析 HTTP 流时，容易因为响应头、Range、长度或 CDN 行为失败。

代理流程：

1. 后台线程用桌面 UA 请求网易云音频地址
2. 写入 `cache/hifi/<songId>_<level>.part`
3. 本机启动 `127.0.0.1` 的 HTTP 服务
4. 按 Range 返回 `audio/flac`，支持拖动
5. MediaPlayer 先读取约 1.5MB 缓冲后开始播放
6. 下载完成写入 `.done`，下次复用
7. 播放追平下载点时不切歌，等待后原地续播

设置页可切换：

- 兼容代理：默认，8.x 更稳
- 官方直链：更接近官方直链播放，失败会自动回退代理

### 5.4 已下载文件

- 下载目录：`Download/云听`
- 优先使用真实文件路径 `file:///...` 传给 MediaPlayer，避免 Android 8.1 不认识 `content://` 下载 URI 的 MIME 类型
- 文件路径不可用时退回 `content://`，再通过 `ParcelFileDescriptor` 交给 MediaPlayer
- 同一首歌下载多个音质时，点哪条记录优先播那条

### 5.5 播放状态

- 播放、暂停、上一首、下一首、拖动
- 播放模式：列表循环 / 单曲循环 / 随机
- 进度保存到 Session，应用重启后可恢复
- 每个歌单有独立进度
- 切歌不会因为第一首 ID 重复而误播；使用对象身份定位

## 6. 下载系统

### 流程

`Downloads.requestDownload(...)`：

1. 后台检查是否已下载
2. 未下载时调用 `NeteaseApi.songUrl`
3. 用 DownloadManager 请求下载
4. 文件保存到 `Download/云听`
5. 记录写入 SharedPreferences
6. 下载页通过 Handler 定时刷新状态

### 失败重试

下载页中状态为 `STATUS_FAILED` 的记录显示「重试」：

- 删除失败请求和失败记录
- 保留同一首歌其他成功下载
- 使用原记录音质重新入队

### MP3 转换

使用 TAndroidLame 将已下载音频转换为 320kbps MP3，输出到：

```text
Download/云听/mp3
```

### 已知限制

Android DownloadManager 本身没有公开的暂停/继续方法，项目里的“暂停”本质上是移除请求、保存记录，再重新入队；网络环境差时仍可能被系统重新调度。

## 7. 听歌识曲

流程：

1. 申请麦克风权限
2. 使用 `AudioRecord` 录制约 5 秒 PCM
3. 从 5 秒中选择能量最高的 3 秒
4. 转成 16bit PCM，Base64 传给 WebView 内部页面
5. 页面加载内置 `afp.wasm.js` / `afp.js` 生成网易云音频指纹
6. `NeteaseApi.recognize()` 调用：
   `https://interface.music.163.com/api/music/audio/match`
7. 默认算法 `shazam_v2`，请求 3 秒指纹
8. 解析返回歌曲并显示可播放结果

注意：

- 指纹必须按 3 秒生成；使用更长的指纹会导致接口匹配不到
- 每次调用生成随机 `sessionId`
- 识别失败会提示没有听到声音、指纹生成超时或网络失败

## 8. 自动更新

### 固定配置

在 `UpdateChecker.kt` 中：

```kotlin
REPO = "huangziyao12/Lyra"
API_URL = "https://api.github.com/repos/$REPO/releases/latest"
MIRRORS = [ghproxy.net, gh-proxy.com, hk.gh-proxy.com, ghfast.top, ghproxy.cfd]
```

换仓库时改 `REPO` 即可；镜像表可按需增删（前缀直接拼在原下载链接前）。

### 检查与下载链路

1. GET `API_URL` 取最新 Release（公开仓库无需 Token；直连失败依次经镜像前缀重试）
2. `tag_name` 去 `v` 前缀与当前 versionName 比较，不大于当前则结束（手动检查提示已是最新）
3. 在 `assets` 里选 `.apk` 附件（`Lyra-x.y.z.apk` 优先，多附件取版本最高），记下 `browser_download_url`、`size`、`digest`
4. 弹出更新弹窗：当前版本 → 最新版本、安装包大小、更新说明前 6 行
5. 并发探测各镜像与 GitHub 直连（Range `bytes=0-262143`，超时 6~8 秒），按「吞吐量（直连×0.45）− 首字节延迟惩罚」排序
6. ≥2MB 且存在支持 Range（206）的源：2MB 分段、最多 4 线程并发；每段失败/过慢换下一个源并用 Range 从已收字节续传；整体失败降级单线程逐源续传
7. 写入 `<目标>.part`，完成后校验大小、SHA256（与 Release 附件 digest 比对）、APK 包名和 versionName
8. 改名保存到 `Download/云听/Lyra-x.y.z.apk`（公共目录不可写时落到应用缓存 `updates/`）
9. 复用已有有效安装包；直接交给系统安装器，或按设置分享给第三方安装器

### 自动构建

`Lyra/ci/android-build.yml`（复制到仓库 `.github/workflows/` 并在 GitHub 网页启用，需 token 带 `workflow` 权限）：推送 `Lyra/**` 或手动触发时用 Gradle 8.9 + JDK 17 构建 `assembleRelease`（固定签名 `keystore/lyra.p12`），上传 artifact；推送 `v*` 标签时把 `Lyra-<版本>.apk` 附到对应 GitHub Release。发新版流程：改 `app/build.gradle.kts` 的 versionCode/versionName → 提交推送 → 打标签 `vX.Y.Z` 推送。

### 安装授权

- Android 8+ 首次安装会要求允许未知来源
- 从授权设置页返回后，`MainActivity.onResume()` 会调用 `UpdateChecker.onResume()` 自动继续安装
- 系统的安装确认弹窗无法通过普通应用绕过

## 9. 设置与持久化

`Store` 使用 SharedPreferences，主要键：

- 登录 Cookie / 用户 Profile
- `quality` 默认音质
- `decoder` 播放内核（`exo` / `media`）
- `hifi_direct` 母带模式
- `third_party_installer` 更新安装方式
- 播放模式
- 会话队列、下标、进度
- 歌单播放进度
- 触感、蓝牙歌词、通知开关等

`CacheStore` 负责 API 缓存，音频缓存使用 Media3 SimpleCache（Android 9+ 开启，Android 8.x 避免高解析缓存兼容问题）。

## 10. Android 8.x 兼容处理

- 液态玻璃在 API <= 27 关闭，使用普通半透明卡片
- 底部导航在 8.x 使用 LegacyTabBar
- 音频缓存在高解析场景下避免 8.x 的 CacheDataSource 问题
- 已下载母带优先真实文件路径
- 高解析流使用本地代理补 HTTP 语义
- MediaPlayer 失败自动回退 ExoPlayer，ExoPlayer 失败也可回退系统内核

## 11. 常见问题排查

### 母带 / 环绕声放不起

1. 检查会员和音源版权
2. 设置 → 母带播放：先试“兼容代理”
3. 系统 MediaPlayer 失败时切 ExoPlayer
4. 下载文件播放失败时删除并重新下载
5. 8.1 高解析依赖本地代理和系统解码，不是所有歌曲都可播

### 下载一直失败

- 查看下载页是否显示“下载失败”
- 点「重试」重新入队
- 试听片段、版权限制、会员限制无法通过重试解决
- 检查 `Download/云听` 目录权限

### 自动更新检查失败

- `api.github.com` 或全部镜像不可达
- 最新 Release 没有 `.apk` 附件
- 附件名不是 `Lyra-x.y.z.apk` 且 tag 不带版本号
- Release 附件的 `digest` 与下载文件不一致（网络劫持或文件损坏会自动丢弃）

### 听歌识曲没结果

- 靠近音源，保持 3 秒清晰音频
- 检查麦克风权限
- 确认没有被通话/其他录音占用
- 3 秒指纹比 8 秒更容易命中网易云接口

## 12. 安全与发布注意

- 不要把登录 Cookie、手机号、验证码写进源码或提交到公开仓库
- 发布版使用仓库内固定签名 `keystore/lyra.p12`（公开口令 `lyra123456`），换签名后系统会提示签名冲突，需要卸载旧版
- 2.6.6 及更早的旧安装包如果是其它签名，首次升级到 2.6.7 需先卸载旧版；之后可自动覆盖升级
- 网易云非官方接口可能随时变更，接口变更导致的功能失效不属于本工程可控制范围
- 仅用于个人学习与试听，不用于商业分发
