<p align="center"><img src="docs/images/cover.png" alt="狂医投屏：iPad、iPhone、安卓手机都能投到投影仪和电视"></p>

# 狂医投屏

把手机、平板的画面和声音投到安卓投影仪、安卓电视或电视盒子上。32 位和 64 位系统都支持，不需要账号，没有广告，只在局域网内工作。

## 下载

到 **[下载页](https://github.com/linzhixiong06/kuangyi-cast/releases/latest)** 选对应的安装包：

| 文件名 | 装在哪里 | 系统要求 |
| --- | --- | --- |
| `KuangYiTouPing-TouYingYi-版本号.apk` | 投影仪、安卓电视、电视盒子 | 安卓 5.0 以上 |
| `KuangYiTouPing-ShouJi-版本号.apk` | 安卓手机 | 安卓 10 以上 |

iPad、iPhone、Mac 不用装任何 App。

## 怎么用

先在投影仪上打开“狂医投屏”，屏幕上会显示设备名、网址和二维码。手机、平板要和投影仪连同一个 Wi-Fi。

<p align="center"><img src="docs/images/projector.png" width="720" alt="投影仪上的首页，显示设备名、网址和二维码"></p>

| 用什么投 | 怎么投 |
| --- | --- |
| iPad、iPhone、Mac 整屏 | 控制中心 → 屏幕镜像 → 选设备名 |
| 安卓手机整屏 | 打开“狂医投屏发送” → 点“投屏到 设备名” |
| 带投屏按钮的视频 App（DLNA） | 点投屏按钮 → 选设备名 |
| 手机里的视频、照片、视频链接 | 扫投影仪上的二维码，在网页里发送 |
| 插在投影仪上的硬盘、U 盘 | 首页 → “播放硬盘 / U 盘里的影片”，或在文件管理器里选“狂医投屏”打开 |

### 手机 App 和网页

手机 App 可以整屏投影，也可以把 APK 安装包直接传给投影仪，不用再插 U 盘。网页不用装 App，扫码就能打开，还能当遥控器用。

<p align="center">
  <img src="docs/images/phone.png" height="520" alt="手机 App：选择投影仪、装软件、省电开关">
  &nbsp;&nbsp;
  <img src="docs/images/web.png" height="520" alt="网页：发送本地视频和链接、遥控播放、装软件">
</p>

### 镜像时的遥控器按键

| 按键 | 作用 |
| --- | --- |
| 确认键 | 切换画面比例：铺满、完整、拉伸 |
| 上键 | 查看帧率、延迟等运行状态 |
| 返回键 | 断开 |

## 常见问题

**搜不到投影仪**：确认在同一个 Wi-Fi；关掉手机上的 VPN 或代理；检查路由器有没有开“AP 隔离”。安卓手机还可以在 App 里手动填投影仪上显示的地址。

**有的视频黑屏或没有声音**：有版权保护的影视 App 会这样，其他投屏软件也一样。

**硬盘里的电影没声音**：多半是 DTS 或杜比音轨。用狂医投屏打开就能听到，支持 DTS、DTS-HD、杜比 AC3、E-AC3、TrueHD，多声道会混成双声道。

**硬盘里的电影有声音没画面，或打不开**：画面由投影仪的芯片解码。10 位 HEVC、杜比视界、AV1 或码率太高的影片，便宜的投影仪可能放不了，换 1080p H.264 的版本。

**画面卡顿**：在投影仪网页里把清晰度改成 720p，再重新连接。

**视频 App 切到后台就断**：手机系统冻结了后台应用。让视频 App 留在前台，或者用小悬浮窗、分屏开着。

**安全吗**：没有配对密码，同一个局域网里的人都能投屏，请不要在公共 Wi-Fi 上使用。安装 APK 需要在投影仪上用遥控器确认。

**不支持**：Google Cast、Miracast，以及三星、LG 等非安卓系统的电视。

## 自己编译

需要 JDK 17 以上、Gradle 8.14、Android SDK 34、NDK 27.0.12077973、CMake 3.22.1，以及 `make`、`perl`。

```sh
./fetch-deps.sh
gradle assembleRelease
```

`app/` 是投影仪接收端，`sender/` 是安卓发送端。自己编译的版本签名不同，不能覆盖安装官方版，需要先卸载。

## 许可证与来源

本项目以 [GPL-3.0](LICENSE) 发布，使用了：

- [jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server)（GPL-3.0）：`app/src/main/cpp` 下的 JNI 桥接、音频引擎和补丁。改动：增加心跳回调 `onFeedback`；丢失的声音包最多等约 0.15 秒（`9001-audio-resend-wait.patch`）；声音缓冲可以边播边调；Java 接口由 Kotlin 改写
- [FDH2/UxPlay](https://github.com/FDH2/UxPlay)（GPL-3.0）：AirPlay 协议实现
- [libplist](https://github.com/libimobiledevice/libplist)（LGPL-2.1）、[FFmpeg](https://ffmpeg.org)（LGPL-2.1）、[OpenSSL](https://www.openssl.org)（Apache-2.0）、[Oboe](https://github.com/google/oboe)（Apache-2.0）
- [AndroidX Media3](https://github.com/androidx/media)（`androidx/media3/decoder/ffmpeg` 下的三个类改自 1.2.1 的 FFmpeg 扩展，原生部分重写）、[ZXing](https://github.com/zxing/zxing)（Apache-2.0）

本项目与 Apple、Google 无关。AirPlay、iPad、iPhone 是 Apple Inc. 的商标。
