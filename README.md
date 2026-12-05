# 班级叫号器 · 安卓版

把 [班级叫号器](https://github.com/github-xiaoli/class-call-system)（v3.1.0）搬到安卓手机上：
**手机当教室那一端，浏览器当老师那一端，两端之间走 P2P 直连**，信令服务器、校外访问页全部复用原项目的。

- 手机装本 App → 它就是原来「教室电脑」的角色：能叫号、能念名、能看摄像头、能被对讲；
- 浏览器（电脑或另一台手机）打开 `https://classcaller.pages.dev` 或同一 WiFi 下的
  `http://手机IP:8848/`，输主机名 + PIN，就能远程叫号、发消息、看教室；
- 数据不出设备：名册、记录、日志、摄像头画面只在手机和浏览器之间走，信令服务器只转发 SDP/ICE。

> 上游是 Windows 桌面程序（Python + Flask）。本仓库是它的安卓移植版，
> 许可证沿用 **GPL-3.0-or-later**，前端页面直接复用上游渲染产物（见 [NOTICE](NOTICE)）。

---

## 1. 这一版迁移了什么

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| **叫号** | ✅ 完整 | 数字键盘 / 点名、备注、叫号语模板、语音播报、叫号记录、重复叫号提醒 |
| **文本消息** | ✅ 完整 | 浏览器发一句话，手机端用语音读出来 |
| **监控（班级监控）** | ✅ 完整 | 摄像头画面（JPEG 快照轮询）+ 教室麦克风声音 + 对讲 |
| **个性化设置** | ✅ 完整 | 叫号语模板与预览、播放次数、提示音（系统/自定义音频）、音量、语音引擎与发音人、语速、重复提醒 |
| **网络设置** | ✅ 完整 | 内嵌 HTTP 服务（同网浏览器直开）、端口、PIN、主机名/识别码、P2P 开关、信令地址、开机自启 |
| 名条管理 | ✅ 附加 | 手动增删 + **CSV 导入**（可选列、追加/覆盖）+ 清空 |
| 运行日志 | ✅ 附加 | 关键动作与崩溃记录，只存本机 |
| 断网告警 | ✅ 附加 | 没网时顶部红条 + 日志；**断网不影响本机叫号**（语音自动退到系统 TTS） |
| 一键自检 | ✅ 附加 | 设置页最下面：权限/摄像头/语音/网络/信令/云端登记/局域网/P2P/提权 逐条出清单，可复制结果 |
| 文件传输 | ❌ 不迁移 | 上游的 `/files` 页仍可打开，但会提示「安卓版没有迁移」 |
| 远程控制（注输入） | ❌ 不迁移 | 同上 |
| 屏幕抓屏 | ❌ 不迁移 | 需要 MediaProjection，每次授权且部分 ROM 会中断；教室看得见的东西用摄像头看 |
| 账号 / 密码 / 激活 / 证书 | ❌ 不迁移 | 上游 v3 已改用 PIN，本版沿用 PIN |
| 内网穿透 / 在线升级 / 管理员后台 | ❌ 不迁移 | 安卓版通过安装新 APK 升级 |

---

## 2. 怎么跑起来（老师视角）

### 2.1 首次启动

1. 装 APK，打开 → 会自动申请**摄像头 + 麦克风**权限（监控和对讲要用，不给也能叫号）；
2. 顶部显示 `主机名 cc-xxxxxx · 等待手机接入`，右边是 **PIN**（6 位，点一下可以改）；
3. 首次联网会自动向信令服务器**申领主机名**（失败会在「设置 → 网络」里写原因）。

### 2.2 浏览器怎么连（两种方式）

| 场景 | 做法 | 数据路径 |
| --- | --- | --- |
| **同一 WiFi**（推荐，最稳） | 手机「设置 → 网络设置」里能看到 `http://192.168.x.x:8848/`，浏览器直接打开，输 PIN | 局域网内 HTTP，不出教室 |
| **不同网络**（校外） | 浏览器打开 `https://classcaller.pages.dev` → 填主机名 + PIN | WebRTC P2P 直连（STUN 打洞，无中继） |

### 2.3 就叫号这一件事

手机主界面：小键盘输学号 →（可选）填备注 → 点「叫号」→ 手机喇叭播报
`请12号张三到王老师办公室，带上作业`，浏览器端同步看到横幅和记录。

浏览器端（`/` 叫号页）操作完全一样，命令走数据通道到手机执行，声音在手机这边出。

---

## 3. 怎么出包（开发者视角）

### 3.1 环境

| 需要 | 版本 | 备注 |
| --- | --- | --- |
| JDK | **21**（编译 Dhizuku 客户端需要） | 17 不行：那个 jar 是 Java 21 字节码 |
| Android SDK | platform **34** + build-tools **34.0.0** | `compileSdk 34`、`targetSdk 34`、`minSdk 21` |
| Gradle | 8.9（用仓库自带 wrapper 即可） | |

### 3.2 正式发布：云端编译（GitHub Actions）

**正式发版一律走云端**，本机只用来快速调试：

1. 改好代码，提交并打标签：
   ```powershell
   git add -A; git commit -m "描述"
   git tag v0.2.9
   git push origin main --tags
   ```
2. GitHub Actions（`.github/workflows/android.yml`）自动：
   - JDK 21 + setup-android 装 SDK；
   - 跑 `python3 tools/check_contract.py` —— **核对网页调用的每个命令安卓端都有实现**
     （页面加了新命令却忘了实现，CI 会直接失败，避免线上点了没反应）；
   - 编译 debug / release 两个 APK；
   - 把 APK 挂到该标签的 Release 上。

   Release 地址：<https://github.com/github-xiaoli/classcaller-next-android/releases>

> 标签已经存在、又想重新出包时：把标签挪到新提交
> （`PATCH /repos/{owner}/{repo}/git/refs/tags/{tag}`，`force=true`），
> 或者删掉标签重打 —— Actions 只在标签**新建**时发布 Release。

### 3.3 本机构建（仅调试用）

```powershell
# 推荐的本地脚本：会把源码镜像到纯 ASCII 路径再编译（中文路径下 aapt2 容易出怪问题）
powershell -ExecutionPolicy Bypass -File tools\build-local.ps1
powershell -ExecutionPolicy Bypass -File tools\build-local.ps1 -Release

# 或者直接用 gradle（路径里不能有中文）
gradlew.bat assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`（脚本会复制到 `dist/`）。

> 本地脚本编译成功后，**正式发版仍以云端 CI 出的包为准**。
> 本地构建只是快一点、方便插上设备马上试。

### 3.4 签名

仓库里的 `keystore/test-release.jks` 是**测试签名**（口令都是 `android`，别名 `classcaller`），
按需求「签名用安卓测试签」：可以直接安装、可以覆盖升级，但**不能上架应用商店**。

> 想换成自己的密钥：改 `app/build.gradle` 的 `signingConfigs.release`，
> 或在 CI 里用 secrets 覆盖。

### 3.5 前端页面怎么来的

`app/src/main/assets/web` 里是**已提交**的上游前端渲染产物（局域网版）。
上游页面更新时重新生成：

```bash
git clone --depth 1 -b 测试 https://github.com/github-xiaoli/class-call-system.git ../upstream
python tools/build_web.py --src ../upstream/v3
```

它做的事：用上游 `templates/` 渲染出 8 个页面 + partials，拷 `static/`，
把 `static/config.js` 里的 `CC_REMOTE` 改成 `false`（这样页面走 `/api/rpc` 而不是 P2P），
再加一个 `local.css` 把没迁移的三个入口从侧边栏藏掉。

---

## 4. 架构

```
浏览器（老师）                                    安卓手机（教室端）
┌──────────────────────────┐                    ┌──────────────────────────────┐
│ classcaller.pages.dev    │                    │  本 App                      │
│ 或 http://手机IP:8848/    │                    │  ├─ ui/     五个页签的原生界面 │
│                          │                    │  ├─ core/   命令表 dispatch() │
│  CC.api(cmd, payload)    │                    │  │          名条/记录/PIN/语音 │
│        │                 │                    │  ├─ http/   内嵌 HTTP + 静态页 │
│        ├── P2P ──────────┼── DataChannel ────►│  ├─ net/    WebRTC 主机       │
│        │   (校外)         │   {t:rpc,cmd,…}    │  └─ priv/   Dhizuku/DO 提权   │
│        └── HTTP ─────────┼── /api/rpc ───────►│                              │
└──────────────────────────┘                    └──────────────────────────────┘
             ▲                                              │
             └──────── signal.xhzx.qzz.io（只转发 SDP/ICE）◄─┘
```

### 4.1 一条命令的生命周期

```
浏览器点「叫号」
  → CC.api("call", {number:"12", note:"带上作业"})
  → P2P 数据通道 {"t":"rpc","id":7,"cmd":"call","payload":{…}}
  → 手机 RtcHost.onRpc() → Core.api().dispatch("call", …)
  → Store 记一笔 + Speaker 排队播报
  → {"t":"rpc-res","id":7,"ok":true,"data":{"phrase":"请12号张三到…"}}
  → 浏览器横幅显示、记录刷新
```

局域网走的是同一个 `dispatch()`，只是外面套了层 `POST /api/rpc`。
**所以「网页叫号」和「本机叫号」永远不会有行为差异。**

### 4.2 目录

```
app/src/main/java/com/xiaoli/xhzx/classcaller/
├── App.java                 进程入口（崩溃日志 + 轻量初始化）
├── Core.java                全局装配：ensure() / start() / restartServices()
├── BootReceiver.java        开机自启
├── CrashLog.java            崩溃记录（files/crash.log）
├── core/
│   ├── Cfg.java             配置（config.json，键名与上游 v3 完全一致）
│   ├── Store.java           SQLite：名条/叫号记录/消息/日志
│   ├── Pin.java             PIN 认证（PBKDF2 + 5 次锁 5 分钟 + 两轮关闭外部访问）
│   ├── Api.java             命令表 dispatch()：所有业务动作
│   ├── Speaker.java         语音队列：提示音 → 在线语音 → 系统 TTS 逐级退让
│   ├── EdgeTts.java         在线自然语音（微软 edge-tts 同款接口）
│   ├── Cameras.java         摄像头列表 + 常驻抓帧（NV21 → JPEG）
│   ├── Identity.java        设备识别码 / 主机名 / 云端申领
│   ├── SignalApi.java       信令服务器的设备名册 REST
│   ├── Tls.java             给老安卓补 ISRG Root X1 信任锚
│   ├── NetUtil.java         局域网 IP / 端口探测
│   ├── Csv.java / Json.java 解析小工具
│   └── ApiError.java
├── net/RtcHost.java         WebRTC 主机：信令、PeerConnection、数据通道 RPC、麦克风轨、对讲
├── http/LocalHttp.java      内嵌 HTTP：静态页面 + /api/rpc + PIN 会话
├── priv/                    设备保护：Priv（门面）/ Protect（真正执行）/ CcAdmin / CcUserService
└── ui/                      MainActivity + 五个页签 + ApiTask + Ui
```

---

## 5. 设备保护（提权）

两条路线，能力不一样，详见 **[docs/提权与设备保护.md](docs/提权与设备保护.md)**：

1. **设为主屏幕应用**（不需要提权）：`设置 → 应用 → 默认应用 → 主屏幕应用` 选本 App，
   开机、按 Home 都会回到叫号界面 —— 这就是「开机自动打开软件」。
2. **设备所有者（只走 Dhizuku，能力最强）**：装 **Dhizuku**（Android 6.0+）并把
   *Dhizuku 自己*激活成设备所有者，然后在本 App 点「Dhizuku 授权」，
   我们的服务会跑在 Dhizuku 的设备所有者进程里借用权限。

> 本 App **不会把自己申请成设备所有者**（这样不会和 Dhizuku 抢、也不会让用户混淆），
> 提权只有 Dhizuku 这一条路。

能禁的：WiFi/移动数据/飞行模式开关、恢复出厂、安全模式、多用户、USB 传文件、
锁屏（含电源键）、Home/最近任务/**长按电源菜单**（Kiosk）、断网检测告警。

默认**不**禁的（避免把设备主人自己也锁在外面，每一项都能在设置页单独勾上）：

| 选项 | 默认 | 说明 |
| --- | --- | --- |
| 专用设备模式（禁装/卸/管应用） | 关 | 开了以后**连本 App 自己都更新不了**（adb install 会被系统拒），维护前务必先撤销 |
| 封住通知栏下拉 | 关 | 效果是通知栏图标还在、但拉不下来，很容易被当成故障 |
| 锁死音量键 | 关 | 需求只是「叫号时把音量设到指定值」，平时应该让用户自己调 |

禁不了的（任何软件都禁不了，别信厂商宣传）：物理长按电源 8~10 秒硬重启、拔电池、拔 SIM、关路由器。

> **踩坑提醒**：一旦把「专用设备模式」打开而没撤销，设备会变成「装不了任何包」，
> 连 `adb install` 都失败。应急办法（设备有 root 时）：
> `adb shell su -c 'am force-stop com.rosan.dhizuku'` —— 停掉唯一能写策略的进程，限制就不再被维持。

> 详细清单（含每条问题的现象 / 根因 / 绕开办法）见 **[docs/已知问题.md](docs/已知问题.md)**。

---

## 6. 兼容性

| 项目 | 取值 | 说明 |
| --- | --- | --- |
| minSdk | **21（Android 5.0）** | 需求要求「不大于安卓 9，越低越好」 |
| targetSdk | 34 | 高版本安卓上按新规则运行 |
| ABI | arm64-v8a / armeabi-v7a / x86_64 | WebRTC 预编译库 |
| 老系统 TLS | 已修 | Android 7.1 之前系统没有 ISRG Root X1，App 内自带该根证书作为额外信任锚 |
| Dhizuku | Android 6.0+ | Dhizuku 自身的下限 |

在低版本上做了这些额外处理：不依赖 AndroidX、不用 `java.time`/Stream（保持 Java 8 字节码）、
摄像头用从 API 1 就有的 `android.hardware.Camera`、HTTP 服务自己实现（不引 NanoHTTPD）、
通知与权限全部按 `Build.VERSION.SDK_INT` 分支。

---

## 7. 排障

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 浏览器一直「正在等待教室电脑上线」 | 手机没连上信令 / 主机名不对 | 「设置 → 网络」看主机名和「云端已登记」状态，点「重新申领主机名」 |
| 提示「设备识别码未在云端登记」 | 云端名册里没有这台设备 | 同上，App 会自动重新申领一次 |
| 局域网打不开 | 手机和浏览器不在同一网段 / 端口被占 | 看「设置 → 网络」里的地址；端口会自动顺延，以页面显示为准 |
| 监控黑屏 | 没给摄像头权限，或摄像头被别的应用占用 | 给权限；把别的相机应用关掉 |
| 没声音 | 手机没装中文语音包，且在线语音失败 | 设置里把引擎改成「只用系统语音」并在系统里装中文语音包；在线语音走 edge → 百度 → 系统 TTS 三级回退 |
| 网页「听教室声音」点了没声音 | **手机麦克风默认是关的**（防回环） | 需要听/对讲时网页会通过 `media.set {mic:true}` 显式请求开麦；若仍无声音，看 App 日志里有没有 `p2p.mic` |
| 装不上（解析包错误） | 已经装过别的签名版本 | 先卸载旧版再装 |
| 装不上（User restriction prevents installing） | 保护生效时开了「专用设备模式」 | 见 [docs/已知问题.md](docs/已知问题.md) 的 P1-4；设备有 root 可 `adb shell su -c 'am force-stop com.rosan.dhizuku'` |

日志都在 App 的「日志」页；崩溃记录在 `日志` 页底部。

**怀疑是信令服务器的问题**：电脑上跑 `python tools\ws_probe.py`，它会完整走一遍 claim → host 接入 → viewer 接入 → offer/answer 定向转发 → release，逐项告诉你哪一步不对（实测记录见 [docs/协议验证.md](docs/协议验证.md)）。

---

## 8. 许可证

GPL-3.0-or-later。见 [LICENSE](LICENSE)、[NOTICE](NOTICE)。
