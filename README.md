# MobileLink Modern

<p align="center">
  <strong>基于 Google Material 3（Material You）与 FlClash 风格重构的三星智能相机 Wi-Fi 传图客户端</strong><br/>
  让 2012–2015 年的三星 Wi-Fi 相机（NX1000 / NX210 / WB / EX2 / DV / QF30 等）在 Android 8 – Android 16/17 新机上稳定流畅运行
</p>

<p align="center">
  <img alt="Android" src="https://img.shields.io/badge/Android-8.0%20~%2017%20(API%2026--36)-3DDC84?logo=android&logoColor=white" />
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white" />
  <img alt="Compose" src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white" />
  <img alt="APK Size" src="https://img.shields.io/badge/Release%20APK-~1.4%20MB-00796B" />
  <img alt="License" src="https://img.shields.io/badge/License-MIT-blue" />
</p>

---

## 为什么要做这个项目？

三星 2013 年发布的官方旧版 **MobileLink**（`targetSdk 15` / Android 4.0）在近几年的 Android 12–17 手机上几乎无法使用：
- 启动后因 `WifiManager.startScan()` 限频返回 `null` 触发 `NullPointerException` 直接闪退；
- 依赖已废弃的 `addNetwork()` / `setWifiEnabled()` / `getLine1Number()` / 隐藏 API 反射；
- 缺少 `bindProcessToNetwork()`，连上无外网的相机热点后流量被 5G 抢走，且缺少 `MulticastLock` 导致 SSDP 发现失败；
- 直接写 `/sdcard/MobileLink/` 在现代分区存储（Scoped Storage）下报错。

**MobileLink Modern** 使用 **Kotlin + Jetpack Compose + Material 3** 完全原生重写了整套客户端与 UPnP/DLNA 通信引擎，并在 **三星 NX1000 + Android 17（含 5G / VPN 共存环境）** 真机实测打通。

---

## 核心特性

### 1. FlClash 灵感 · Google Material You 界面
- **动态取色与多主题**：支持 Android 12+ Material You 莫奈动态取色、6 套预设谷歌风主题色、跟随系统 / 浅色 / 深色以及 **OLED 纯黑模式**。
- **模块化 Bento 仪表盘**：实时连接状态大卡、会话计时器、Wi-Fi 路由状态、媒体统计、本次传输速率与手机可用存储一目了然。
- **自适应导航**：手机竖屏底部 `NavigationBar`，横屏/平板自动切换左侧 `NavigationRail`，全面适配 Edge-to-Edge 与预测性返回手势。
- **内置实时协议日志**：随时查看 SSDP / UPnP / HTTP 握手与传输细节并一键复制排障。

### 2. 面向 Android 8 – 17 的现代网络与协议栈
- **应用内三星相机 Wi-Fi 自动扫描 + 记住免选直连**：
  - 打开 App 或点击连接时自动扫描周围 Wi-Fi 并**仅过滤显示三星相机前缀热点**（`AP_SSC_` / `NX` / `WB` / `DV` / `EX2` / `ST200` / `MV900` / `QF30` / `GC_`）；
  - 首次确认连接后自动记住精确的 `(SSID, BSSID)`，下次打开只要相机 Wi-Fi 开启即可通过 Android `WifiNetworkSpecifier` 自动免选直连，彻底告别跳去系统 Wi-Fi 设置。
- **自动绑定客户端 `wlan0` 路由**：通过 `ConnectivityManager.bindProcessToNetwork()` 与 `Network.bindSocket()` 强制把相机局域网流量锁定在 `wlan0`，并主动过滤掉 Android 16/17 个人热点（`ap0` / `LOCAL_NETWORK`）与 5G / VPN（`tun0`）干扰。
- **全模式协议兼容（旧版 MobileLink + 新版 Samsung SMART CAMERA App）**：
  - 按相机网关子网自动识别模式并切换协议：
    - **`192.168.101.1`（新版 MobileLink）**：支持 **SSDP `1901` + `1900` 双端口发现**、`/smp_6_` 快速直连、多层级目录递归与流式分页浏览；
    - **`192.168.103.1`（AutoShare 自动分享）**：实现完整 `S2L/1.0` 协议（相机 `801–803` 握手 + 手机 `1801` 接收服务端），拍一张自动推送到手机相册；
    - **`192.168.104.1`（SelectivePush 相机选图推送）**：实现 `/sp/control`（相机 `8100–8103` + 手机 `18100` `100 Continue` 接收服务端）；
    - **`192.168.107.1`（Smart Camera 3.0 ModeManager）**：支持端口 `7788 /mode/control` 握手与 `7789 /eventCallback` 回调；
    - **`192.168.16.1` 等经典老固件**：完整兼容 2012 年 MobileLink、QF30/EX2 HTTP/1.0 裸 Socket 与宽松 XML 清洗（自动转义非法 `&`）。

### 3. 传输调优与秒开相册体验
- **小窗裸 Socket 引擎**：针对 2012 年嵌入式 RTOS 协议栈设置低窗口缩放 `SO_RCVBUF` + `TCP_NODELAY`，配合 `WIFI_MODE_FULL_LOW_LATENCY` 低延迟性能锁、CPU 传输唤醒锁以及传输期暂停缩略图抢占，实测稳定跑满老相机物理上限并支持 `Range` 断点续传。
- **持久化稳定缩略图缓存 + 流式秒连**：
  - 记住相机上次服务地址，重连发现耗时压至 ~0.4 秒，流式分页拿到首批照片即刻展示；
  - 缩略图与预览图使用**稳定内容键（`文件名 + 大小 + 日期`）**持久化保存在 `filesDir/thumb_cache`（抗重连、抗网段变化、抗系统自动清缓存），连接后自动后台预热进内存，二次打开相册一屏秒出零转圈。
- **全链路竖拍方向自动纠正**：缩略图、中等图预览与本地原图全部自动解析 EXIF `Orientation`（含无 EXIF 缩略图的分辨率兜底判断），竖屏照片自动顺时针转正显示。
- **原图 / 社交快速图一键切换**：
  - **全尺寸原图（`JPEG_LRG`）**：保存完整 2000 万像素原图用于精修存档；
  - **社交快速图（`JPEG_MED`）**：拉取相机内置中等分辨率图（约 300–500 KB），**2–3 秒一张**发朋友圈/微信极快。
- **本地原图秒开与离线相册**：
  - 已下载照片重连相机时自动比对 `MediaStore` 与本地历史标绿，点击直接从手机闪存秒开**本地全尺寸原图**（支持 5 倍双指缩放、零 Wi-Fi 流量）；
  - 未连接相机时也能在 App 内直接浏览、缩放与一键分享所有已保存到 `Pictures/MobileLink` 与 `Movies/MobileLink` 的照片和视频。

---

## 通信架构

```mermaid
flowchart LR
    A["三星相机 Soft-AP<br/>(例: NX1000 · 192.168.16.1)"] <-->|"1. Wi-Fi 直连 / bindProcessToNetwork"| B["MobileLink Modern<br/>(Android 8 ~ 17)"]
    A <-->|"2. SSDP 组播 + 单播网关发现"| B
    A <-->|"3. XML 设备描述 (User-Agent: SEC_DSC_*)"| B
    A <-->|"4. UPnP ContentDirectory SOAP Browse"| B
    A -->|"5. 32KB 小窗裸 Socket HTTP 下载"| C["MediaStore 系统相册<br/>Pictures/MobileLink & Movies/MobileLink"]
```

---

## 已知支持 / 兼容机型

理论上兼容所有开放标准 UPnP `MediaServer / ContentDirectory:1` 服务的老款三星智能相机（默认已取消硬编码白名单拦截）：

- **NX 系列**：`NX1000`（已真机完整验证）、`NX20`、`NX210`、`NX300`、`NX2000` 等
- **WB / ST / DV / MV / EX / QF 系列**：`WB150`、`WB300`、`WB850`、`ST200`、`DV300`、`DV500`、`MV900`、`EX2`、`QF30` 等

---

## 快速上手

1. 前往 [Releases](https://github.com/weijuns/MobileLink-Modern/releases) 下载最新 `MobileLink-v2.3.1-release.apk`（仅约 **1.4 MB**）安装到手机。
2. 在三星相机上将拨盘切至 **Wi-Fi → MobileLink / AutoShare**，等待相机开启热点（如 `AP_SSC_NX1000_...`）。
3. 打开 **MobileLink**（首次授予位置/附近 Wi-Fi 权限），首页会自动扫描并显示附近三星相机热点，点击「确认连接」即可直连并自动记住该相机，以后打开免选自动直连。
4. 进入 **「相机相册」** 即可秒开预览、筛选「未下载」、切换「原图 / 快速图」并批量保存到手机相册。

> 提示：若手边暂时没有实体相机，可在仪表盘点击 **「进入演示模式」** 完整体验界面与导出流程。

---

## 从源码构建

环境要求：JDK 17+（推荐 JDK 21）、Android SDK Platform 36。

```bash
git clone https://github.com/weijuns/MobileLink-Modern.git
cd MobileLink-Modern

# 指定本地 Android SDK 路径（或通过 ANDROID_HOME 环境变量）
echo "sdk.dir=/path/to/your/android/sdk" > local.properties

# 编译 Release APK
./gradlew assembleRelease
```

编译产物位于 `app/build/outputs/apk/release/app-release.apk`。

---

## 免责声明与开源协议

- 本项目为基于公开标准 UPnP/DLNA 协议及兼容需求独立编写的第三方开源客户端，与 Samsung Electronics 无任何官方关联，不包含任何原厂二进制或源码资产。
- 基于 [MIT License](LICENSE) 开源。
