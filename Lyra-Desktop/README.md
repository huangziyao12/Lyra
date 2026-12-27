# Lyra Desktop 2.6.8 — 网易云音乐第三方 Windows 客户端

基于原 Android 版 Lyra 2.6.6（Kotlin 源码）重制与优化的 Windows 桌面版：Electron 33 + 原生 HTML/CSS/JS 渲染层，主进程负责全部网络请求、加密、持久化、下载与在线更新。界面参考 **YesPlayMusic**（Electron 网易云客户端）与 **LxMusic / LX Music**（洛雪音乐）的极简玻璃拟态风格，同时保留原版 Lyra 的品牌红 `#EC4141`、液态玻璃与黑胶唱片语言。

- GitHub 开源仓库：<https://github.com/huangziyao12/Lyra>
- 最新发布：<https://github.com/huangziyao12/Lyra/releases/latest>
- 许可证：MIT

## 一、交付物

| 文件 | 说明 |
| --- | --- |
| `release\Lyra-Setup-2.6.8-x64.exe` | 64 位 NSIS 安装版（约 79 MB），可选安装目录、生成开始菜单与桌面快捷方式 |
| `release\Lyra-Setup-2.6.8-ia32.exe` | **32 位** NSIS 安装版（约 73 MB），适合 32 位 Windows / 老机器 |
| `release\Lyra-Portable-2.6.8-x64.exe` | 64 位便携版（约 78 MB），免安装双击即用 |
| `release\Lyra-Portable-2.6.8-ia32.exe` | **32 位**便携版（约 73 MB），免安装双击即用 |
| `release\win-unpacked\`、`release\win-ia32-unpacked\` | 免解压目录版（x64 / ia32），含已写入 Lyra 图标与版本信息的 `Lyra.exe` |
| `Lyra-Desktop\` | 完整工程源码（`npm start` 可直接运行，`npm run dist` 分别打 x64 与 ia32） |

## 二、2.6.8 更新内容

- **新增 32 位（ia32）版本**：Electron 33.4.11 的 `win32-ia32` 构建，安装版与便携版都有；`npm run dist` 依次执行 `electron-builder --win --x64` 和 `--win --ia32`，产物名带 `-x64` / `-ia32` 后缀。
- **更新器按架构选附件**：`pickAsset(release, arch)` 在 32 位客户端里优先选 `*-ia32.exe`，64 位选 `*-x64.exe`，不会再误下另一架构的安装包；不带架构后缀的旧附件（≤ v2.6.7）仍兼容。
- **歌词支持滚轮滑动**：歌词区改为原生滚动容器（隐藏滚动条、上下渐隐遮罩），鼠标滚轮可自由上下翻阅；浏览时暂停自动跟唱抢滚动条并显示「滚轮浏览中 · 稍候回到当前歌词」提示，停手约 3.6 秒后平滑回到当前歌词行；点击任意歌词行立即跳转并恢复自动跟随；播放页/纯歌词切换、窗口缩放都会重新居中当前行。
- **按钮布局调整**：全屏播放页的**音质按钮移到倍速按钮左侧**（底部右侧依次为 `音质 → 倍速 → 队列 → 音量`），顶部右侧不再放音质按钮；纯歌词模式下按钮位置与普通模式保持一致，右上角按钮切换为「退出纯歌词」并高亮，从播放条歌词按钮直接进入纯歌词时按钮状态同步正确。

## 三、在线更新与镜像加速（2.6.7 起）

公开仓库无需配置任何 Token，安装后即可自动检查与升级：

1. **检查更新**：启动 6 秒后自动检查 GitHub `releases/latest`（6 小时内不重复），也可在 设置 → 关于 → 「检查更新」或侧栏「发现新版本」手动触发；GitHub API 直连失败时自动走镜像重试。版本按 semver 比较，按本机架构选择 `Lyra-Setup-*-x64.exe` / `Lyra-Setup-*-ia32.exe` 附件（兼容旧的无后缀附件）。
2. **自动镜像加速**：下载前并发探测 `ghproxy.net`、`gh-proxy.com`、`hk.gh-proxy.com`、`ghfast.top`、`ghproxy.cfd` 与 GitHub 直连（各取 256 KB 采样测 TTFB 与吞吐），按「镜像优先 + 吞吐量」排序；大文件（≥ 4MB）且镜像支持 Range 时，切成 2 MB 分段、最多 4 条连接并发拉取聚合带宽；单条连接持续低于 32 KB/s 或卡住 15 秒自动换源，并从已下载位置用 Range 断点续传；全部源不可用时回退单线程逐源续传。
3. **完整性校验**：下载完成后与 GitHub Release 附件自带的 `sha256:` digest 比对，不一致立即丢弃损坏文件并报错；通过后写入 `下载\Lyra\updates\`，弹窗变为「立即安装并重启」。
4. **安装**：点击后拉起 NSIS 安装包并自动退出当前进程，避免文件占用；弹窗内有进度条、当前镜像名、实时速度、已下载/总大小。
5. **开关**：设置 → 「更新与下载加速」可分别关闭「自动检查更新」与「镜像自动加速」（关闭后仅使用 GitHub 直连）。

测试覆盖（`test/update.js` 29 项 + `test/update-real.js` + `test/ui-268.js` 17 项 UI 检查）：

- 版本比较、附件选择（含 x64/ia32 架构匹配与旧附件兼容）、真实 GitHub 检查（已是最新）、模拟新版本弹窗/侧栏提示/进度/就绪；
- 镜像测速选优、断流换源 + Range 续传、SHA256 篡改拦截、远端旧版本忽略、开关持久化；
- 真实公网：用真实 Release 附件经 `ghproxy.net` / `GitHub 直连` 多源并发下载，SHA256 与 GitHub digest 一致；
- 2.6.8 UI：歌词容器可滚动、滚轮浏览暂停跟随并显示提示、停手自动回到当前歌词、点击歌词跳转、音质在倍速左侧、纯歌词模式按钮与居中（开发态与打包后的 32 位 exe 均实测 17/17 通过）。

## 四、对原 Android 项目的移植与研究结论

原项目是 Kotlin 编写的网易云第三方客户端，核心三块：

- **`Crypto.kt`**：`weapi` 加密（AES-128-CBC 两次 + 无填充 RSA `modPow`，IV `0102030405060708`，preset key `0CoJUm6Qyw8W8jud`）。
- **`NeteaseApi.kt`**：推荐歌单 / 新歌、四类搜索（单曲/歌单/歌手/专辑）、账号与用户歌单、歌单详情、歌手/专辑、私人 FM、喜欢、歌单增删改、歌词、播放地址（含 `sky/vivid` 音质所需 `os=android; appver=9.5.61` 与 `immerseType=c51`）、二维码/短信/密码登录、匿名注册与登出。
- **`Models.kt` / `Store.kt` / `Ui.kt`**：8 档音质与降级链、歌词正则解析、PC 设备 Cookie 伪造、配色与启动图标。

桌面版在 `src/main/` 中逐项重写：`crypto.js`（weapi/md5/匿名用户名）、`api.js`（全部接口）、`store.js`（Cookie/资料/设置/喜欢/历史/下载/搜索历史/歌单进度持久化到 `%APPDATA%\Lyra\lyra-data.json`）、`downloads.js`、`updater.js`、`main.js`。

## 五、相对原版的优化点

1. **主进程原生网络栈**：所有请求走 Electron 主进程，内存 TTL 缓存 + 搜索四类并发，避开渲染层 CORS 与混合内容限制。
2. **音质自动降级链**：`jymaster → hires → lossless → exhigh → higher → standard`，`sky/jyeffect → lossless`；请求失败自动尝试下一档，播放失败自动跳下一首。
3. **本地文件最高音质优先**：已下载歌曲优先读取本地最高音质文件，离线可播。
4. **真流式下载**：替代 Android `DownloadManager` 的假暂停——`.part` 临时文件 + Range 断点续传，支持暂停/继续/重试/取消/删除，重复下载不同音质自动区分文件名。
5. **系统级集成**：无边框窗口 + 原生窗口按钮、托盘（最小化到托盘/上一首/播放暂停/下一首/退出）、全局媒体键、Windows SMTC（系统媒体控件与任务栏缩略图按钮）、单实例锁。
6. **界面重做（YesPlayMusic / LX Music 风格）**：深/浅两套极光玻璃主题（暗 `#09090e`、亮 `#f3f3f7`、品牌红 `#EC4141`）跟随系统切换；黑胶唱片封面、歌词居中滚动（支持鼠标滚轮翻阅歌词、停手自动回到当前行）、翻译对照、纯歌词模式（按钮布局与普通模式一致）、全屏播放页；自定义右键菜单、队列抽屉、音质菜单、骨架屏与空状态。
7. **体验细节**：搜索历史、最近播放、喜欢列表本地即时缓存再与服务端合并；歌单详情增量补齐缺失歌曲；快捷键（空格、方向键、`Ctrl+K` 聚焦搜索、`Ctrl+←/→` 前进后退、`Esc` 关闭浮层）；进度每 4 秒持久化，重启续播；未登录点收藏/喜欢时引导登录并支持扫码、短信、密码三种方式；文件名合法化。
8. **打包适配本机环境**：绕过 electron-builder 自带 winCodeSign 解压（含 macOS 符号链接）失败的问题，改为 `afterPack` 钩子用缓存里的 `rcedit` 写入 `icon.ico` 与 Lyra 版本信息。

## 六、快捷键与常用操作

| 操作 | 快捷键 / 入口 |
| --- | --- |
| 播放 / 暂停 | 空格 |
| 上一首 / 下一首 | 方向键左 / 右（或全局媒体键） |
| 聚焦搜索 | Ctrl + K |
| 后退 / 前进 | Ctrl + ← / → |
| 关闭弹窗、菜单、全屏播放页 | Esc |
| 全屏播放页 | 点击右下角封面或播放条封面/歌名 |
| 纯歌词模式 | 播放条歌词按钮进入；全屏页右上角「纯歌词 / 退出纯歌词」切换 |
| 浏览歌词 | 鼠标滚轮在歌词区上下滚动，停手约 3.6 秒自动回到当前歌词；点击任意歌词行跳转并恢复跟随 |
| 音质 / 倍速 | 全屏页底部右侧：音质按钮在倍速左侧 |
| 主题切换 | 设置 → 外观（跟随系统 / 深色 / 浅色） |
| 检查更新 | 设置 → 关于 → 检查更新；或侧栏「发现新版本」入口 |

## 七、目录结构

```
Lyra-Desktop/
├─ package.json              # 依赖与 electron-builder 打包配置
├─ build/
│  ├─ make-icons.js          # 离屏渲染生成 icon.png / icon-256.png / tray.png
│  ├─ icon.ico               # 安装包与 exe 图标（16–256 多尺寸）
│  └─ after-pack.js          # 打包后 rcedit 注入图标与版本信息
├─ src/
│  ├─ main/                  # main.js / api.js / crypto.js / store.js / downloads.js / updater.js
│  ├─ preload/preload.js     # 显式 API 白名单（contextBridge）
│  └─ renderer/              # index.html / css/styles.css / js/{util,player,views,app}.js
├─ test/                     # smoke.js / interactions.js / ui-268.js / update.js / update-real.js / diag.js / run.js / shots/
└─ release/                  # 打包产物（x64 与 ia32）
```

## 八、开发与构建

```powershell
cd C:\Users\Gigabyte\Desktop\开发\项目\Lyra\Lyra-Desktop
npm start                 # 开发运行
npm run test:smoke        # 冒烟测试（截图输出到 test\shots）
node test/run.js test/ui-268.js   # 2.6.8 UI 检查（17 项；加 LYRA_TEST_EXE=release\win-ia32-unpacked\Lyra.exe 可测打包版）
npm run test:update       # 更新逻辑测试（29 项，含模拟 feed、镜像与架构附件选择）
npm run test:update-real  # 真实镜像下载验证（下载真实 Release 附件并校验 SHA256）
npm run dist              # 依次打包 x64 与 ia32 的 NSIS 安装版 + 便携版
```

发布新版本流程：改 `package.json` 的 `version` → `npm run dist` → 在 GitHub 创建同名 tag 的 Release，上传 4 个附件：`Lyra-Setup-x.y.z-x64.exe`、`Lyra-Setup-x.y.z-ia32.exe`、`Lyra-Portable-x.y.z-x64.exe`、`Lyra-Portable-x.y.z-ia32.exe`；旧版本客户端下次自动检查时即会提示升级，并经镜像加速下载对应架构的安装包。

## 九、未移植项与说明

- Android 版的「听歌识曲（WASM 音频指纹）」与本地 MP3 转码未移植到桌面版。
- 无损 / Hi-Res / 沉浸声等音质受网易云账号 VIP 状态限制，未登录时接口会返回 `exhigh`，属正常行为。
- 本项目为个人学习与试听用途的第三方客户端，与网易云音乐官方无关。