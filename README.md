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
- **系统原生热点直连**：支持 Android 10+ `WifiNetworkSpecifier` 面板按前缀（`NX` / `WB` / `DV` / `EX2` / `ST200` / `MV900` / `QF30` / `AP_SSC_`）一键直连相机热点，也兼容手动在系统 Wi-Fi 连接。
- **自动绑定 Wi-Fi 路由**：通过 `ConnectivityManager.bindProcessToNetwork()` 与 `Network.bindSocket()` 强制把相机局域网流量锁定在 `wlan0`，彻底绕开 5G 抢网与 VPN（如 FlClash `tun0`）拦截。
- **三重设备发现机制**：同时执行 `MulticastSocket`（`IP_MULTICAST_IF = wlan0` + `MulticastLock`）组播 M-SEARCH、相机网关单播 M-SEARCH 与常用描述地址探测；内置宽松 XML 清洗，自动转义三星老固件 XML 中的未转义 `&` 字符。
- **完整双代协议兼容（旧版 MobileLink + 新版 Samsung SMART CAMERA App）**：
  - 兼容新版固件（如升级固件后的 NX1000 / NX300 / NX3000 / WB350F 等，`AP_SSC_*` 热点）的 **端口 `7788 /mode/control`（SEC Mode Server）握手**、事件回调端口 `7789 /eventCallback`、`Access-Method: manual` 与多代 `User-Agent`（`SEC_DSC_*` / `SEC_RVF_ML_*` / `SEC_ML_*`）自动协商；
  - 支持 `/smp_6_`、`/smp_2_` 等描述路径，支持多层级嵌套目录递归浏览与 `ObjectID 0 / 8 / 5` 自动回退；
  - 同时完全向下兼容 2012 年旧固件、QF30/EX2 HTTP/1.0 裸 Socket 与 `ssdp:byebye` 离线感知。

### 3. 传输调优与丝滑相册体验
- **小窗裸 Socket 引擎**：针对 2012 年嵌入式 RTOS 协议栈在 `connect()` 前设置 `SO_RCVBUF = 32KB` + `TCP_NODELAY`，配合 `WIFI_MODE_FULL_LOW_LATENCY` 低延迟性能锁、CPU 传输唤醒锁以及传输期暂停缩略图抢占，实测稳定跑满老相机物理上限并支持 `Range` 断点续传。
- **原图 / 社交快速图一键切换**：
  - **全尺寸原图（`JPEG_LRG`）**：保存完整 2000 万像素原图用于精修存档；
  - **社交快速图（`JPEG_MED`）**：拉取相机内置中等分辨率图（约 300–500 KB），**2–3 秒一张**发朋友圈/微信极快。
- **秒开看图与本地原图识别**：
  - 未下载照片点击 **0 秒**先显缩略图，后台 1–2 秒渐进升级为 `JPEG_MED` 高清预览；
  - 已下载照片重连相机时自动比对 `MediaStore` 与本地历史标绿，点击直接从手机闪存秒开**本地全尺寸原图**（自动修正 EXIF 竖拍方向、支持 5 倍双指缩放、零 Wi-Fi 流量）。
- **离线本地相册**：未连接相机时也能在 App 内直接浏览、缩放与一键分享所有已下载到 `Pictures/MobileLink` 与 `Movies/MobileLink` 的照片和视频。
- **现代分区存储（Scoped Storage）**：Android 10–17 无需存储权限即可通过 `MediaStore` 原子写入系统相册，缩略图缓存隔离在私有 `cacheDir`。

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

1. 前往 [Releases](https://github.com/weijuns/MobileLink-Modern/releases) 下载最新 `MobileLink-v2.0.0-release.apk`（仅约 **1.4 MB**）安装到手机。
2. 在三星相机上将拨盘切至 **Wi-Fi → MobileLink**，等待相机开启热点。
3. 打开 **MobileLink**，点击仪表盘中的 **「相机热点直连（推荐）」** → 选择对应前缀（如 `NX`）→ 连接（若使用系统 Wi-Fi 手动连接，遇到“无互联网”提示请选择**保持连接**，再返回 App 点击右下角 **「搜索相机」**）。
4. 进入 **「相机相册」** 即可流畅预览、筛选「未下载」、切换「原图 / 快速图」并批量保存到手机相册。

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
