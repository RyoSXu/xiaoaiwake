# 小爱免声纹唤醒 (xiaoaiwake)

> **免 Root、免声纹校验、支持多人口头与客厅远场唤醒** 的小米/澎湃 OS「小爱同学」离线语音唤醒桥接工具。

![平板界面预览](docs/screenshot-tablet.png)

---

## 为什么做这个项目？

在 Xiaomi Pad 等小米/澎湃 OS 设备上，系统内置的「小爱同学」语音唤醒强依赖声纹识别——换一个人喊、距离稍远、或平板放在桌面当智能屏使用时常常无法通过声纹校验；但通过系统标准 `ACTION_ASSIST` 意图直接唤起小爱界面时，系统会直接进入收音监听而**跳过声纹拦截**。

**xiaoaiwake** 利用本地离线轻量化关键词识别引擎（`sherpa-onnx` + Zipformer 中文拼音唤醒模型）持续低功耗监听麦克风，检测到唤醒词后播放你指定的应答声并拉起系统「小爱同学」，实现像智能音箱一样的无门槛全员唤醒体验。

---

## 核心特性

### 1. 纯本地离线远场唤醒
- **无需 Root**：不修改系统文件、不 Hook 系统进程，安装即可使用。
- **远场声学链路**：优先选用 `CAMCORDER`（远场麦克风）+ 系统硬件降噪（NS）+ 回声消除（AEC），并内置自适应远场软件自动增益（AGC，可调 `1.0x ~ 10.0x`）。
- **静音节能（VAD）**：环境安静超过 2 秒后自动暂停神经网络推理以降低功耗（配合 400ms 环形预卷缓冲，开口瞬间无缝补送句首），实测澎湃 OS 平板静置后台 CPU 占用低至 `0% ~ 3%`。
- **自定义唤醒词**：默认 `x iǎo ài t óng x ué @小爱同学`，支持按声母韵母格式自定义并一键恢复默认。

### 2. 低延迟应答与小爱音量同步
- **毫秒级响应链路**：`40ms` 超短音频帧 + `numTrailingBlanks = 0` + TTS 语音前后静音自动裁剪 + `SoundPool` 内存预加载，触发即播。
- **三种应答方式**：
  - **澎湃系统提示音**：直接读取本机 `/system/media/audio/` 下澎湃内置提示音（水滴、风铃、木琴、气泡等）或系统铃声库，支持「提示音同时唤起」。
  - **语音回应（系统 TTS）**：调用系统 TTS（如小米语音引擎 `我在`），支持 `|` 分隔多句随机回应、音色选择、语速/音调调节，并采用 `220ms` 重叠提前拉起策略避免回应词被小爱误录。
  - **自定义本地音频**：支持导入本地音频文件。
- **小爱独立通道音量同步**：所有提示音、TTS 与自定义音频统一路由至系统 **`AUDIO_STREAM_ASSISTANT`（小爱同学独立音量通道）**，默认开启「跟随小爱同学音量」开关（1:1 原生响度），关闭后可在当前小爱音量基础上 `1% ~ 100%` 对数曲线微调。

### 3. 智能冷却与精细参数控制
- **自动检测冷却（默认开启）**：唤醒拉起小爱后自动检测系统录音状态，小爱释放麦克风约 `0.4 秒`后立即恢复唤醒监听；也可关闭开关改为手动固定 `1 ~ 15 秒`。
- **全参数双向手填**：所有滑块参数（`语速`、`音调`、`回应音量`、`唤醒阈值`、`唤醒增益`、`远场增益`、`冷却时间`）均支持拖动调节与右侧数字框精确输入，自定义悬停式 Tooltip 参数说明。

### 4. 静默运行支持
- **从最近任务隐藏**：开启后退出主界面自动从系统多任务卡片中隐藏，后台服务继续监听。
- **开机自启开关**：设备重启或更新后尝试自动恢复监听（受 Android 14/15 后台麦克风启动策略限制，若开机阶段被系统拦截，会发一条恢复提示通知）。
- **静默通知渠道**：常驻服务使用 `IMPORTANCE_MIN` 静默通知渠道（`xiaoai_wake_silent`），不响铃、不弹窗、不在状态栏显示图标；应用内提供**「通知管理」**快捷入口，关闭该通知分类即可彻底不显示通知而不影响后台监听。

---

## 环境要求

- Android 8.0+（`minSdk 26`，推荐 Android 13~15 / MIUI / HyperOS）
- 设备架构：**`arm64-v8a`**（常见中高端手机/平板均支持）
- 设备已安装可响应 `android.intent.action.ASSIST` 的小爱同学或系统语音助手

---

## 首次使用配置指南

1. **授予运行时权限**：打开 App 点击「授予权限」，允许**录音权限**（必需）与通知权限。
2. **关闭自带小爱语音唤醒**：进入平板「系统设置 -> 小爱同学 -> 语音唤醒」，关闭系统自带语音唤醒，避免声纹拦截或抢占麦克风。
3. **澎湃 OS / MIUI 后台保活与拉起权限**（点击 App 内「应用详情」与「电池白名单」设置）：
   - 开启 **自启动**
   - 其他权限中允许 **后台弹出界面** 与 **锁屏显示**（必需，否则息屏/后台喊唤醒词无法弹出小爱窗口）
   - 省电策略设为 **无限制**
4. **（可选）彻底隐藏常驻通知**：点击 App 内「通知管理」，关闭 `后台语音唤醒监听（静默）` 通知开关。
5. **（可选）通过 ADB 快速授权**：
   ```bash
   adb shell pm grant io.github.ryosxu.xiaoaiwake android.permission.RECORD_AUDIO
   adb shell appops set io.github.ryosxu.xiaoaiwake SYSTEM_ALERT_WINDOW allow
   adb shell appops set io.github.ryosxu.xiaoaiwake RUN_IN_BACKGROUND allow
   adb shell appops set io.github.ryosxu.xiaoaiwake RUN_ANY_IN_BACKGROUND allow
   adb shell appops set io.github.ryosxu.xiaoaiwake 10021 allow
   adb shell dumpsys deviceidle whitelist +io.github.ryosxu.xiaoaiwake
   ```
   > 说明：`appop 10021` 为 MIUI/HyperOS 的「后台弹出界面」权限码。

---

## 从源码构建

本项目采用标准 Android Gradle 结构（不将大型第三方 `.aar` 与 `.onnx` 模型提交进 Git 仓库），构建时 Gradle 会自动从上游仓库下载所需依赖。

### 方式一：Android Studio / Gradle 构建（推荐）

- 要求：JDK 17、Android SDK (`compileSdk 34`, `build-tools 34.0.0`)、Gradle `8.7`

```bash
git clone https://github.com/RyoSXu/xiaoaiwake.git
cd xiaoaiwake
gradle assembleDebug
```

> 首次构建会自动运行 `:app:downloadSherpaDeps` 任务，下载 `sherpa-onnx-2.0.3.aar` 与 `sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01-mobile` 模型到 `app/libs/` 和 `app/src/main/assets/kws/`（已加入 `.gitignore`）。

### 方式二：GitHub Actions 自动打包

仓库已内置 [`.github/workflows/build.yml`](.github/workflows/build.yml)：
- 每次 `push` / `pull_request` 会自动编译并上传 Debug / Release APK 构建产物；
- 推送 `v*` 标签（例如 `v1.0.0`）时会自动创建 GitHub Release 并附带 APK（若配置了 `RELEASE_KEYSTORE_BASE64` 等 Secrets，则会使用正式签名密钥签名 Release APK）。

### 方式三：免 Gradle 本地工具链脚本

如仅配置了独立 Android SDK + JDK 17，可使用 [scripts/build-local.ps1](scripts/build-local.ps1)：

```powershell
$env:XIAOAIWAKE_TOOLCHAIN = "<你的工具链目录>"
powershell -ExecutionPolicy Bypass -File scripts/build-local.ps1
```

---

## 常见问题 (FAQ)

- **为什么屏幕上还会有绿色麦克风图标？**  
  这是 Android 12+ 的系统级隐私指示器，只要有任何 App 在后台采集音频就会强制显示，免 Root 无法隐藏。
- **开启「从最近任务隐藏」后怎么保活？**  
  隐藏出最近任务后，系统多任务视图不再显示卡片（也就无法卡片加锁），因此请务必在「应用详情」中开启**自启动**和**省电策略：无限制**。
- **为什么安装时不能直接覆盖我之前测试的旧包名？**  
  公开版已将应用包名正式定为 `io.github.ryosxu.xiaoaiwake`，可安全卸载旧版测试包名后再安装。

---

## 开源致谢与第三方声明

本项目在完全合规的前提下使用了以下优秀的开源项目与公开模型（详细许可原文见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)）：

| 组件 / 模型 | 上游项目 | 版本 / 说明 | 开源协议 |
| --- | --- | --- | --- |
| 离线关键词识别引擎 | [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | `v2.0.3` Android AAR | Apache-2.0 |
| 中文唤醒词识别模型 | [sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01-mobile](https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models) | WenetSpeech L (10000h) / icefall Zipformer ONNX | Apache-2.0 |
| 运行时标准库 | [JetBrains/kotlin](https://github.com/JetBrains/kotlin) | `kotlin-stdlib` `2.0.21`（`sherpa-onnx` AAR 依赖） | Apache-2.0 |

> **非官方声明**：「小爱同学」「小米」「澎湃 OS / HyperOS」为小米科技有限责任公司商标。本项目为独立开源工具，与小米官方无任何从属或合作关系，仓库及编译产物均不打包任何小米专有闭源组件或系统音频资产。

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
