# 构建与核验

最低版本为 Android 8.0（API 26），目标版本为 API 36。

| 版本 | 应用 ID | versionCode |
| --- | --- | --- |
| 1.1 Beta 1 · 轻沐·测试 | `app.qingmu.water.preview` | 2 |
| 1.0 · 轻沐 | `app.qingmu.water` | 1 |

## 构建 Android 应用

使用 JDK 21、Android SDK Platform 36 和 Build Tools 36.0.0。配置 `ANDROID_HOME`，或者在本地 `local.properties` 设置 `sdk.dir`。首次构建需要下载 Gradle 和 Maven 依赖。

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assemblePreview
```

Windows 使用 `gradlew.bat`。测试构建启用 R8 和资源裁剪，输出 `app/build/outputs/apk/preview/app-preview.apk`。它使用本机构建环境的调试证书签名，关闭应用调试功能。不同电脑的调试证书通常不同。

运行 `:app:assembleRelease` 可生成 `app/build/outputs/apk/release/app-release-unsigned.apk`。如需安装自编译版本，请在 Android Studio 用 **Generate Signed Bundle / APK** 生成并保管自己的签名。仓库不含发行私钥。签名不同的安装包不能直接相互覆盖。

源码主目录为 [app/src/main/java/com/hualala/linyu](../app/src/main/java/com/hualala/linyu)，沿用上游的源码命名空间。测试目录为 [app/src/test](../app/src/test)。演示校区和 TEST-03 水表来自离线测试，发布包不包含这些测试界面数据。

## 核验 1.1 Beta 1

```sh
sha256sum QingMu-1.1-beta.1.apk
apksigner verify --verbose --print-certs QingMu-1.1-beta.1.apk
```

| 项目 | 值 |
| --- | --- |
| 文件字节数 | 2,426,700 |
| 文件 SHA-256 | `0e1d30497e225c58bc94b9fc29516693cdb97cfb2b8cfb30abcd90b8976b49eb` |
| 测试签名证书 SHA-256 | `42619b44efd131cb80815676f2ad55f938049470071c055d0f636cf1cb93b9df` |

测试版在设备上校验公开邀请码，不能用它限制特定身份的用户。校园账号登录和用水授权仍由趣智校园处理。

## 核验轻沐 1.0

在已下载 APK 的目录中运行。第二个命令使用 Android SDK Build Tools 中的 `apksigner`。

```sh
sha256sum QingMu-1.0.apk
apksigner verify --verbose --print-certs QingMu-1.0.apk
```

Windows 也可以用 `Get-FileHash .\QingMu-1.0.apk -Algorithm SHA256` 检查文件。

| 项目 | 值 |
| --- | --- |
| 文件字节数 | 2,444,143 |
| 文件 SHA-256 | `f140b26f0fd96865068bf1f75eaf594b5b0c878541016ae695d5e269dc7c1138` |
| 签名证书 SHA-256 | `e7be3b3e2246a43a94725457ddc6400746b6566cf51f710d477777ca7cddb748` |
| 签名方案 | APK Signature Scheme v2 和 v3 |

## 大小与测试范围

将文件字节数除以 1,048,576 换算为 MiB。对比样本为[应用宝的趣智校园](https://sj.qq.com/appdetail/com.klcxkj.zqxy) 6.5.31（版本号 681）。不同版本的体积可能变化。

| 安装包 | 文件字节数 | APK 大小 |
| --- | ---: | ---: |
| 趣智校园 6.5.31 | 196,784,025 | 187.67 MiB |
| 轻沐 1.0 | 2,444,143 | 2.33 MiB |

两份安装包的大小相差约 98.76%。在 x86_64 模拟器初次安装且未登录时，Android 9 设置页显示总占用 6.65 MB，Android 15 显示 6.48 MB。实际占用因设备、系统和应用数据而异。

1.0 发行构建的 139 项离线测试通过。Debug Lint 报告 0 项错误、66 项警告和 8 项提示。Android 9 和 15 的模拟器已检查登录页与充值选择页。离线测试不发短信、不连接真实水表、不触发支付。各校设备、实际计费与小程序跳转仍需在当地核实。

[回到项目首页](../README.md)
