# Lyra Desktop 2.6.6 — 网易云音乐第三方 Windows 客户端

基于原 Android 版 Lyra 2.6.6（Kotlin 源码）重制与优化的 Windows 桌面版：Electron 33 + 原生 HTML/CSS/JS 渲染层，主进程负责全部网络请求、加密、持久化与下载。界面参考 **YesPlayMusic**（Electron 网易云客户端）与 **LxMusic / LX Music**（洛雪音乐）的极简玻璃拟态风格，同时保留原版 Lyra 的品牌红 `#EC4141`、液态玻璃与黑胶唱片语言。

## 一、交付物

| 文件 | 说明 |
| --- | --- |
| `release\Lyra-Setup-2.6.6.exe` | NSIS 安装版（约 82 MB），可选安装目录、生成开始菜单与桌面快捷方式 |
| `release\Lyra-Portable-2.6.6.exe` | 便携版（约 82 MB），免安装双击即用 |
| `release\win-unpacked\` | 免解压目录版，含已写入 Lyra 图标与版本信息的 `Lyra.exe` |
| `Lyra-Desktop\` | 完整工程源码（`npm start` 可直接运行，`npm run dist` 重新打包） |

两个安装包均已对打包后的可执行文件跑通全部冒烟与交互测试（退出码 0）。

## 二、对原 Android 项目的移植与研究结论

原项目是 Kotlin 编写的网易云第三方客户端，核心三块：

- **`Crypto.kt`**：`weapi` 加密（AES-128-CBC 两次 + 无填充 RSA `modPow`，IV `0102030405060708`，preset key `0CoJUm6Qyw8W8jud`）。
- **`NeteaseApi.kt`**：推荐歌单 / 新歌、四类搜索（单曲/歌单/歌手/专辑）、账号与用户歌单、歌单详情、歌手/专辑、私人 FM、喜欢、歌单增删改、歌词、播放地址（含 `sky/vivid` 音质所需 `os=android; appver=9.5.61` 与 `immerseType=c51`）、二维码/短信/密码登录、匿名注册与登出。
- **`Models.kt` / `Store.kt` / `Ui.kt`**：8 档音质与降级链、歌词正则解析、PC 设备 Cookie 伪造、配色与启动图标。

桌面版在 `src/main/` 中逐项重写：`crypto.js`（weapi/md5/匿名用户名）、`api.js`（全部接口）、`store.js`（Cookie/资料/设置/喜欢/历史/下载/搜索历史/歌单进度持久化到 `%APPDATA%\Lyra\lyra-data.json`）、`downloads.js`、`main.js`。

## 三、相对原版的优化点

1. **主进程原生网络栈**：所有请求走 Electron 主进程，内存 TTL 缓存 + 搜索四类并发，避开渲染层 CORS 与混合内容限制。
2. **音质自动降级链**：`jymaster → hires → lossless → exhigh → higher → standard`，`sky/jyeffect → lossless`；请求失败自动尝试下一档，播放失败自动跳下一首。
3. **本地文件最高音质优先**：已下载歌曲优先读取本地最高音质文件，离线可播。
4. **真流式下载**：替代 Android `DownloadManager` 的假暂停——`.part` 临时文件 + Range 断点续传，支持暂停/继续/重试/取消/删除，重复下载不同音质自动区分文件名。
5. **系统级集成**：无边框窗口 + 原生窗口按钮、托盘（最小化到托盘/上一首/播放暂停/下一首/退出）、全局媒体键、Windows SMTC（系统媒体控件与任务栏缩略图按钮）、单实例锁。
6. **界面重做（YesPlayMusic / LX Music 风格）**：深/浅两套极光玻璃主题（暗 `#09090e`、亮 `#f3f3f7`、品牌红 `#EC4141`）跟随系统切换；黑胶唱片封面、歌词居中滚动、翻译对照、纯歌词模式、全屏播放页；自定义右键菜单、队列抽屉、音质菜单、骨架屏与空状态。
7. **体验细节**：搜索历史、最近播放、喜欢列表本地即时缓存再与服务端合并；歌单详情增量补齐缺失歌曲；快捷键（空格、方向键、`Ctrl+K` 聚焦搜索、`Ctrl+←/→` 前进后退、`Esc` 关闭浮层）；进度每 4 秒持久化，重启续播；未登录点收藏/喜欢时引导登录并支持扫码、短信、密码三种方式；文件名合法化。
8. **打包适配本机环境**：绕过 electron-builder 自带 winCodeSign 解压（含 macOS 符号链接）失败的问题，改为 `afterPack` 钩子用缓存里的 `rcedit` 写入 `icon.ico` 与 Lyra 版本信息（ProductName `Lyra`、FileVersion `2.6.6`）。

## 四、快捷键与常用操作

| 操作 | 快捷键 / 入口 |
| --- | --- |
| 播放 / 暂停 | 空格 |
| 上一首 / 下一首 | 方向键左 / 右（或全局媒体键） |
| 聚焦搜索 | Ctrl + K |
| 后退 / 前进 | Ctrl + ← / → |
| 关闭弹窗、菜单、全屏播放页 | Esc |
| 全屏播放页 / 纯歌词 | 点击右下角封面或播放条封面 |
| 主题切换 | 设置 → 外观（跟随系统 / 深色 / 浅色） |

## 五、目录结构

```
Lyra-Desktop/
├─ package.json              # 依赖与 electron-builder 打包配置
├─ build/
│  ├─ make-icons.js          # 离屏渲染生成 icon.png / icon-256.png / tray.png
│  ├─ icon.ico               # 安装包与 exe 图标（16–256 多尺寸）
│  └─ after-pack.js          # 打包后 rcedit 注入图标与版本信息
├─ src/
│  ├─ main/                  # main.js / api.js / crypto.js / store.js / downloads.js
│  ├─ preload/preload.js     # 显式 API 白名单（contextBridge）
│  └─ renderer/              # index.html / css/styles.css / js/{util,player,views,app}.js
├─ test/                     # smoke.js / interactions.js / diag.js / run.js / shots/
└─ release/                  # 打包产物
```

## 六、开发与构建

```powershell
cd C:\Users\Gigabyte\Desktop\开发\项目\Lyra\Lyra-Desktop
npm start                 # 开发运行
npm run test:smoke        # 冒烟测试（截图输出到 test\shots）
npm run dist              # 重新打包 Windows NSIS + 便携版
```

## 七、未移植项与说明

- Android 版的「听歌识曲（WASM 音频指纹）」与本地 MP3 转码未移植到桌面版。
- 无损 / Hi-Res / 沉浸声等音质受网易云账号 VIP 状态限制，未登录时接口会返回 `exhigh`，属正常行为。
- 本项目为个人学习与试听用途的第三方客户端，与网易云音乐官方无关。