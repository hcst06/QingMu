![轻沐 QingMu · 校园洗澡，轻一点。Android 8.0+](docs/images/qingmu.png)

# 轻沐 QingMu

用蓝牙找水表，或扫描设备码开始洗澡。首页能查余额，单独充值可以直接从登录页进入。

**[下载 1.1 测试版 APK](https://raw.githubusercontent.com/hcst06/QingMu/30f2df18318b349438ede1823f6ad961dd859a19/QingMu-1.1-beta.1.apk)**　·　[查看邀请码和发布说明](https://github.com/hcst06/QingMu/releases/tag/v1.1.0-beta.1)　·　[使用指南](docs/quick-start.md)　·　[下载 1.0 正式版](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-1.0.apk)

轻沐是**趣智校园第三方 Android 客户端**，适用于 Android 8.0 及以上系统。各校设备和账号规则可能不同，首次试用请保留官方应用。

**首次打开「轻沐·测试」需输入[测试邀请码](https://github.com/hcst06/QingMu/releases/tag/v1.1.0-beta.1)。** 本机验证一次即可。测试版与 1.0 正式版可以同时安装，登录和订单数据各自独立。切换前请先结束原订单。

<p align="center">
  <img src="https://raw.githubusercontent.com/hcst06/QingMu/30f2df18318b349438ede1823f6ad961dd859a19/QingMu-1.1-invite.png" alt="首次启动的邀请验证页" width="34%">
  &nbsp;&nbsp;
  <img src="https://raw.githubusercontent.com/hcst06/QingMu/30f2df18318b349438ede1823f6ad961dd859a19/QingMu-1.1-order.png" alt="水表返回时限后的用水页和手动停止按钮" width="34%">
</p>

上图为 1.1 测试版的离线演示。倒计时取决于水表返回的时限，图中时长仅为示例。

## 洗澡

1. **选水表**　用本人已绑定学校的账号登录，核对校区。靠近设备，点「蓝牙搜设备」或「扫设备码」。
2. **确认开水**　比对机身编号和预扣金额。点击「确认开水」将提交用水请求，按学校规则计费。使用蓝牙表时请保持蓝牙开启，让手机留在附近。
3. **停止并结算**　离开前确认现场已经停水、订单已经结束。退出界面或断开蓝牙不会停水。状态不明确时先核实官方订单，必要时联系学校热水服务方。

**1.1 测试版新增超时自动结算。** 只有水表在开水时返回有效时限，轻沐才会显示倒计时，到时尝试停水并结算。没有时限时请手动停止。手机断网、蓝牙断开或后台服务受限时可能延迟或失败，离开前仍要确认停水。[使用说明](docs/quick-start.md#超时自动结算)

## 充值

已登录时点余额下的「去充值」。只想充值时，直接点登录页下方的「只想充值？打开趣智校园小程序」。

支付宝尝试直达充值页，微信尝试打开小程序首页，进入后再点「充值」。付款在趣智校园小程序内完成。先核对小程序主体、学校、本人手机号和金额。

[![点击下载轻沐操作演示，涵盖蓝牙、扫码、开水、停水与充值](docs/images/video.png)](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-1.0-demo-mobile.mp4)

[下载 1.0 操作演示（45.5 秒）](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-1.0-demo-mobile.mp4)。视频采用离线演示数据、合成普通话旁白和原创配乐，未包含 1.1 的邀请验证与倒计时。

[1080p 完整视频](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-1.0-demo.mp4) · [中文字幕](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-1.0-demo.srt) · [视频封面](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-1.0-cover.png) · [图文说明 PDF](https://raw.githubusercontent.com/hcst06/QingMu/749a0762a588b9aafe112d6e472eb081654629e4/QingMu-guide.pdf)

## 安装与核验

1.1 测试版安装包为 2.31 MiB，页首封面标注的 2.33 MiB 为 1.0 正式版大小。

| 版本 | 文件 SHA-256 |
| --- | --- |
| [1.1 Beta 1](https://github.com/hcst06/QingMu/releases/tag/v1.1.0-beta.1) | `0e1d30497e225c58bc94b9fc29516693cdb97cfb2b8cfb30abcd90b8976b49eb` |
| [1.0 正式版](https://github.com/hcst06/QingMu/releases/tag/v1.0.0) | `f140b26f0fd96865068bf1f75eaf594b5b0c878541016ae695d5e269dc7c1138` |

[权限与数据](docs/privacy.md) · [构建、测试与签名校验](docs/build.md) · [校验文件](https://raw.githubusercontent.com/hcst06/QingMu/30f2df18318b349438ede1823f6ad961dd859a19/SHA256SUMS.txt)

提交问题时请隐去手机号、验证码、设备码、订单和支付信息。学校服务或扣费问题请直接联系对应热水服务方。

## 轻沐和 LinYu 有什么关系？

[淋浴（LinYu）3.2.1](https://github.com/yehu-imei/linyu/tree/v3.2.1) 是另一款开源应用。轻沐沿用了它的登录、设备通信和订单处理代码，重新设计了界面，集中保留用水和充值功能。轻沐使用独立包名 `app.qingmu.water` 和独立签名，**无需安装 LinYu**。

## 开源许可

源码使用 [MIT 许可](LICENSE)。感谢 [LinYu Contributors](LICENSE-LinYu.txt) 提供的上游实现，原始许可同时保留在 APK 的 assets 中。各依赖遵循各自的许可，详见 [Apache 2.0](LICENSE-Apache-2.0.txt)。趣智校园、支付宝和微信等名称及商标归各自权利人所有。
