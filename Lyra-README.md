# Lyra · 网易云第三方客户端

原生 Android 客户端，使用 Kotlin + 平台 View 实现，包名 `com.yunting.app`，当前版本 **2.6.6**。

> 非网易云音乐官方客户端，仅供个人学习、开发与试听。歌曲版权归网易云音乐及版权方所有。

## 主要功能

- 首页歌单推荐、私人 FM、搜索（歌曲 / 歌手 / 专辑 / 歌单）
- 歌单详情、搜索歌单内歌曲、继续播放、每个歌单独立进度
- 我喜欢的音乐、红心收藏、歌单收藏/取消收藏、自己歌单删除（两级确认）
- 歌手页、专辑页、播放队列、播放模式、倍速、后台媒体通知
- 播放页：黑胶唱片、歌词居中/翻译、纯歌词模式、进度条、音质切换
- 下载到 `Download/云听`，支持多选、批量下载、暂停/继续、失败重试、转 MP3
- 听歌识曲（内置 WASM 音频指纹）
- 蓝奏云自动检查更新，可保存到下载目录、复用安装包、系统安装或分享给第三方安装器
- Android 8.x 液态玻璃兼容降级
- 播放内核：ExoPlayer（Media3）与系统 MediaPlayer
- 超清母带：兼容代理 / 官方直链两种模式

## 快速开始

```bash
cd YunTing
# 按本机 SDK 路径创建 local.properties
printf 'sdk.dir=/opt/android-sdk\n' > local.properties
/opt/android-tools/gradle-8.9/bin/gradle :app:assembleDebug --no-daemon
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

更完整的架构、目录、模块、播放链路、构建说明和注意事项见 [PROJECT_GUIDE.md](PROJECT_GUIDE.md)。

## 技术栈

- Kotlin 2.0.21 / Android Gradle Plugin 8.5.2
- compileSdk / targetSdk 34，minSdk 26
- Media3 ExoPlayer 1.4.1
- Android 平台 View（无 Compose 页面）
- TAndroidLame（MP3 转换）
- LiquidGlass 第三方 View

## 注意

- 应用使用网易云音乐非官方接口，接口可能随官方调整失效。
- 更新地址与分享密码写在 `UpdateChecker.kt`，换发布地址时需要同步修改。
- 当前工程按本机环境保留了 `gradle.properties` 中的 aapt2 路径，换机器构建时请按本机 SDK 调整。
