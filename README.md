# install-to-tv

把 APK 装到电视 / 盒子的 Android 应用：**手机给电视装、电视给自己装，都不需要电脑，也不需要 root**。

应用内置一份 32 位 ARM 的静态 `adb`（`app/src/main/assets/adb`），运行时释放到应用私有目录并执行，
所以整台电视只有这一个 App 就能完成「连接调试 → 选 APK → 安装」的全过程。

- 包名：`com.tv.adbinstall`
- 版本：1.18（versionCode 19）
- 最低支持：Android 5.0（API 21），targetSdk 28
- 界面：横屏/竖屏自适应，遥控器方向键 + 确定键即可全程操作

---

## 功能

四个页签：

| 页签 | 能做什么 |
| --- | --- |
| **设置** | 填目标地址（默认 `127.0.0.1:5555` = 本机）；「获取 ADB 权限」自动 `start-server → connect → devices` 校验，失败会自动断开重连、重启 server 重试；检查更新；Android 11+ 无线调试配对 |
| **搜索设备** | 扫同一网段 1–254 的指定端口（默认 5555），点结果直接连接；也可手动填 `IP:端口` 连接 |
| **文件目录** | 浏览 `/sdcard`，列出目录和可安装文件（`.apk`、`.1`，例如 `xxx.apk.1`），选中即安装；ADB 不通时自动改用系统安装器 |
| **推送文件** | 电视上起一个 HTTP 服务（56789，被占用自动 +1），手机扫码或在浏览器打开上传文件到 `/sdcard/AdbInstaller`，回「文件目录」直接装 |

其他行为：

- **安装到别的设备**：先在「搜索设备」连上那台设备（或手动填它的 `IP:端口`），再回「文件目录」选 APK。
- **电视首次连接会弹「允许 USB 调试吗」**：勾选“始终允许”，之后不再询问；日志区会给出提示。
- **安装失败会翻译原因**：签名冲突、空间不足、Android 版本太低、APK 损坏、test-only 等。
- **支持从其它应用打开/分享 APK 进来**（`VIEW` / `SEND`，含 `file://`）。
- **设备文件夹里的 `.1` 文件**（分卷下载或被下载器改名成 `xxx.apk.1`）也能直接选装。
- **每次安装使用独立的缓存文件**，不会出现「点 A 取消后再点 B 还是装 A」的问题。

---

## 它是怎么工作的

1. `assets/adb`（ARM 32 位静态二进制）在首次使用时释放到 `files/adb`，`chmod +x`，并校验 ELF 头与大小；
   版本号记在 `SharedPreferences`（`settings/adb_version`），升级应用后会自动重新释放。
2. adb 用独立 server 端口 **5039**（`-P 5039`），避免和系统 adb 抢 5037；
   `HOME` / `TMPDIR` / `ANDROID_SDK_HOME` 都指向应用私有目录，ADB 密钥因此留在本应用内。
3. 每条 adb 命令都有 600 秒看门狗，卡住会自动杀掉，避免界面一直“忙”。
4. 安装走 `adb -s <目标> install -r -d <路径>`；失败且错误表明通道不可用（unauthorized / offline / no devices 等）时，
   自动回退到系统安装器（`ACTION_VIEW` + 本应用的 `ApkProvider`）。

---

## 目录结构

```
app/src/main/java/com/tv/adbinstall/          ← 业务代码：Kotlin
├── MainActivity.kt       4 个页签的界面与流程编排
├── AdbRunner.kt          内置 adb 的释放/执行、devices 输出判定、连接重试
├── LanScanner.kt         网段扫描、单端口探测、配对后 30000-45999 端口发现
├── UpdateChecker.kt      版本检查与下载（本仓库 Releases / version.json，多镜像兜底）
├── HttpFileServer.kt     推送文件用的 HTTP 服务（上传页、multipart、/files JSON、端口回退）
├── UploadPage.kt         上传页 HTML
├── QrPainter.kt          上传地址二维码（4 模块白边 + 整数缩放）
├── Util.kt               版本比较、目标地址规范化、体积格式化等纯函数
└── ApkProvider.kt        content:// 提供缓存里的 APK 给系统安装器

app/src/main/java/io/nayuki/qrcodegen/   二维码编码库（第三方，Java 源码，见下方“第三方”）
app/src/main/assets/adb                  内置的 ARM 静态 adb
app/src/test/java/com/tv/adbinstall/     48 个自动化测试（JUnit + Robolectric）
```

---

## 构建

需要 JDK 17、Android SDK（compileSdk 34、build-tools 35+）。
业务代码是 **Kotlin**（`org.jetbrains.kotlin.android` 2.1.20，Gradle 会自动下载），
只有第三方二维码库 `io.nayuki.qrcodegen` 保持 Java 源码。

```bash
# 本地开发（无签名配置时 release 产出未签名包）
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease

# 装到设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

仓库没有附带 Gradle Wrapper；如果你的环境里没有 `gradlew`，用本机 gradle 直接跑同样命令
（`gradle :app:assembleDebug`），或执行一次 `gradle wrapper` 生成 wrapper 后提交。

---

## 测试

```bash
./gradlew :app:testDebugUnitTest
```

48 个用例，覆盖：

| 测试类 | 用例 | 覆盖点 |
| --- | --- | --- |
| `UtilTest` | 6 | 版本号比较、目标地址规范化、体积格式化、异常描述 |
| `AdbRunnerTest` | 4 | `-P 5039` 命令行拼装、`adb devices` 输出判定、ELF 识别、流复制 |
| `LanScannerTest` | 7 | 网段前缀、端口探测、扫描回调与取消、配对端口发现 |
| `HttpFileServerTest` | 10 | 真实 HTTP：multipart 上传落盘、重名加后缀、路径穿越清洗、`/files` JSON、上传页、错误方法、端口回退 |
| `UpdateCheckerTest` | 7 | GitHub/version.json 解析、`httpGet`、下载进度与失败、404 |
| `QrPainterTest` | 3 | 生成的二维码能被 zxing 解回原 URL、白边与缩放 |
| `MainActivityTest`（Robolectric） | 11 | 启动即设置页、页签切换、扫描端口解析、目录列表（含 `.1`）、日志裁剪、adb 资源释放、连续安装用独立缓存文件、ADB 不可用时回退系统安装器、推送页起服务 |

---

## 应用内更新

「设置 → 检查更新」只查**本仓库**：

| 顺序 | 地址 |
| --- | --- |
| 1 | `https://gh-proxy.org/https://api.github.com/repos/shengdingbox/install-to-tv/releases/latest` |
| 2 | `https://cdn.jsdelivr.net/gh/shengdingbox/install-to-tv@main/version.json` |
| 3 | `https://gh-proxy.org/https://raw.githubusercontent.com/shengdingbox/install-to-tv/main/version.json` |
| 4 | `https://raw.githubusercontent.com/shengdingbox/install-to-tv/main/version.json` |

拿到版本号后比较 `versionName`，发现更新则下载 APK，并校验**包名必须是本应用、versionCode 必须更大**，
不通过就丢弃。下载地址来自 Releases 资产或 `version.json` 的 `apk` 字段（位于 `UpdateChecker.java` 顶部常量，集中可改）。

发版建议：

1. 改 `app/build.gradle.kts` 里的 `versionCode` / `versionName`；
2. 打 tag（如 `v1.17`）并在 GitHub 上发布 Release，附上签名后的 APK；
3. 在默认分支放一个 `version.json`：

```json
{ "versionCode": 18, "versionName": "1.17", "apk": "https://github.com/shengdingbox/install-to-tv/releases/download/v1.17/install-to-tv-1.17.apk" }
```

如果你在国内网络下有自己的加速域名，改 `UpdateChecker.GH_PROXY_PREFIX` 即可（三处地址都会跟着变）。

---

## 签名

签名材料**不入库**。要出正式包，在项目根目录建 `keystore.properties`（已在 `.gitignore` 里）：

```properties
storeFile=/绝对路径/release.jks
storePassword=******
keyAlias=******
keyPassword=******
```

没有这个文件时，`assembleRelease` 产出的是未签名包（`app-release-unsigned.apk`），
可以自己 `apksigner sign` 或用 Android Studio 的签名向导。

---

## 持续集成 / 发布（GitHub Actions）

工作流文件：`.github/workflows/build.yml`，**仅手动触发**。

**触发**：仓库 → Actions → 左侧 `Build & Release` → `Run workflow`，可填：

| 输入 | 说明 |
| --- | --- |
| `version_name` | 版本名，如 `1.18`；留空用 `app/build.gradle.kts` 里的值 |
| `version_code` | versionCode（整数），如 `19`；留空同上 |
| `draft` | 发布成草稿（不公开） |
| `prerelease` | 标记为预发布 |
| `update_version_json` | 是否顺带把 `version.json` 提交回 `main`（应用内更新兜底用，默认开） |

**它做什么**：装 JDK 17 + Android SDK → 跑 48 个单元测试 → 构建 Release APK →
读 APK 里的实际 versionName/versionCode → 命名成 `install-to-tv-<版本>.apk` →
上传为 Artifact → 建/更新 Release（tag 为 `v<版本>`）→ 可选地把 `version.json` 推回 `main`。

**签名用 Secrets**（仓库 Settings → Secrets and variables → Actions，全部可选）：

| Secret | 说明 |
| --- | --- |
| `KEYSTORE_BASE64` | 你的 keystore 文件内容：`base64 -w0 release.jks` |
| `KEYSTORE_PASSWORD` | keystore 口令 |
| `KEY_ALIAS` | key 别名 |
| `KEY_PASSWORD` | key 口令（不填则用 `KEYSTORE_PASSWORD`） |

工作流会用它们生成 `keystore.properties`（该文件已被 `.gitignore` 忽略，不会入库）。
**没有配这些 Secrets 时**：仍会跑测试并构建，但只产出**未签名** APK 并作为 Artifact 保留，不会创建 Release
（未签名的包装了也没用），同时会在运行日志里给出 warning。

> 想本地跑一次同样的流程验证：`gradle :app:assembleRelease -PversionCode=99 -PversionName=9.9-test`，
> 版本号会被命令行的 `-P` 覆盖。

---

## 权限与网络访问

声明的权限：

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 检查更新、局域网连 adb、跑推送服务 |
| `ACCESS_NETWORK_STATE` | 判断网络状态 |
| `REQUEST_INSTALL_PACKAGES` | 回退到系统安装器时需要 |
| `READ/WRITE_EXTERNAL_STORAGE` | 浏览 `/sdcard` 选 APK、接收上传的文件（targetSdk 28，Android 10+ 建议授予“所有文件访问”） |

网络行为，一张表说清：

- **外网**：只有「检查更新」会联网，就是上面那 4 个地址（以及它们返回的 APK 下载地址）。
- **内网**：扫描时并发探测同网段 1–254 的指定端口；ADB 连接的是你填写的目标 `IP:端口`。
- **入站**：打开「推送文件」页签时，本机在 56789（或 +1 后的端口）监听 HTTP，同一 WiFi 下的人可以访问上传页面，
  文件落在 `/sdcard/AdbInstaller`。它是明文 HTTP 且无鉴权，不用这个功能时请切走该页签。

---

## 已知限制

- 只扫 **5555** 这类固定端口；Android 11 的「无线调试」连接端口是随机的，需要用配对面板（设置页）配对后自动探测，或手动填 `IP:端口`。
- 设备端「允许 USB 调试」必须人工点一次，无法绕过。
- 真正的 **split APK**（base + config 多个分卷）需要 `adb install-multiple`，本应用目前按单 APK 安装。
- 内置 adb 是 32 位 ARM 静态二进制，只能跑在 ARM 设备上（电视/盒子基本都是），x86 模拟器不能执行。

---

## 第三方

- `io.nayuki.qrcodegen`：Nayuki 的 QR Code 生成库（MIT 许可），源码见 `app/src/main/java/io/nayuki/qrcodegen/`。
- 仓库暂未包含 LICENSE 文件；如需开源发布，请自行补一个（例如 MIT / Apache-2.0）。
