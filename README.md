# 狂医投屏

把手机、平板的画面投到安卓投影仪或电视盒子上。32 位和 64 位系统都支持，不需要账号，没有广告，只在局域网内工作。

| 用什么投 | 怎么投 |
| --- | --- |
| iPad、iPhone、Mac 整屏 | 控制中心 → 屏幕镜像（AirPlay），画面和声音一起传 |
| 安卓手机整屏 | 手机装“狂医投屏发送”（安卓 10 以上），打开后点设备名 |
| 带投屏按钮的视频 App | 走 DLNA，选投影仪的名字 |
| 本地视频、照片、视频链接 | 浏览器打开投影仪上显示的网址，或扫二维码 |
| 给投影仪装 APK | 手机上的“狂医投屏发送”或投影仪网页都能传，再用遥控器确认安装 |

## 两个 App

- `app/`：接收端，装在投影仪或电视盒子上，安卓 5.0 以上，`armeabi-v7a`（32 位）和 `arm64-v8a`（64 位）
- `sender/`：安卓发送端，装在手机上，安卓 10 以上

## 特点

- H.264 硬件解码，默认 30 帧，1080p；硬件不够时自动用 720p
- 遥控器：确认键换画面比例（铺满、完整、拉伸），上键看运行状态，返回键断开
- 断开后可以马上重连；发送端突然消失约 25 秒后自动清理
- DLNA 断流时保留进度，恢复后接着放
- 安卓发送端断线自动重连，跟不上时自动降清晰度，可把手机屏幕调到最暗省电

## 已知限制

- 有版权保护的影视 App 会黑屏或没有声音
- AirPlay 中途不能改清晰度，降到 720p 后要重新连接一次
- 不支持 Google Cast 和 Miracast
- 同一局域网内的任何人都能投屏，没有配对密码，请不要在公共 Wi-Fi 上使用

## 编译

需要 JDK 17 以上、Android SDK 34、NDK 27.0.12077973、CMake 3.22.1，以及 `make`、`perl`。

```sh
./fetch-deps.sh
gradle assembleRelease
```

根目录没有 `signing.jks` 时使用调试签名。用自己的密钥：把它命名为 `signing.jks`（别名 `key`），密码放在环境变量 `KS_PASS`。

## 发布新版本

1. 修改 `app/build.gradle`、`sender/build.gradle` 里的版本号，更新 `RELEASE_NOTES.md`
2. 推送到 `main`，等自动编译检查通过
3. 在 Actions → 编译与发布 → Run workflow，自动签名并发布 Release

首次使用前，在 Settings → Secrets and variables → Actions 添加 `KEYSTORE_BASE64`（密钥文件的 Base64）和 `KS_PASS`（密钥密码）。

## 许可证与来源

本项目以 [GPL-3.0](LICENSE) 发布，使用了：

- [jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server)（GPL-3.0）：`app/src/main/cpp` 下的 JNI 桥接、音频引擎和补丁。改动：增加心跳回调 `onFeedback`；Java 接口由 Kotlin 改写
- [FDH2/UxPlay](https://github.com/FDH2/UxPlay)（GPL-3.0）：AirPlay 协议实现
- [libplist](https://github.com/libimobiledevice/libplist)（LGPL-2.1）、[FFmpeg](https://ffmpeg.org)（LGPL-2.1）、[OpenSSL](https://www.openssl.org)（Apache-2.0）、[Oboe](https://github.com/google/oboe)（Apache-2.0）
- [AndroidX Media3](https://github.com/androidx/media)、[ZXing](https://github.com/zxing/zxing)（Apache-2.0）

本项目与 Apple、Google 无关。AirPlay、iPad、iPhone 是 Apple Inc. 的商标。
