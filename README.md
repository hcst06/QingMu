![轻沐 QingMu · 校园洗澡，轻一点。Android 8.0+，安装包 2.33 MiB](docs/images/qingmu.png)

# 轻沐 QingMu

用蓝牙找水表，或扫描设备码开始洗澡。首页能查余额，单独充值可以直接从登录页进入。

**[下载 Android 安装包](https://github.com/hcst06/QingMu/releases/download/v1.0.0/QingMu-1.0.apk)**　·　[看 45.5 秒演示](https://github.com/hcst06/QingMu/releases/download/v1.0.0/QingMu-1.0-demo-mobile.mp4)　·　[使用指南](docs/quick-start.md)　·　[全部发布文件](https://github.com/hcst06/QingMu/releases/tag/v1.0.0)

轻沐是基于 [LinYu 3.2.1](https://github.com/yehu-imei/linyu/tree/v3.2.1) 改编的**趣智校园第三方客户端**，由社区独立构建。支持 Android 8.0 及以上系统，包名为 `app.qingmu.water`。各校设备和账号规则可能不同，首次试用请保留官方应用。

## 洗澡

1. **选水表**　用本人已绑定学校的账号登录，核对校区。靠近设备，点「蓝牙搜设备」或「扫设备码」。
2. **确认开水**　比对机身编号和预扣金额。点击「确认开水」将提交用水请求，按学校规则计费。使用蓝牙表时请保持蓝牙开启，让手机留在附近。
3. **停止并结算**　离开前确认现场已经停水、订单已经结束。退出界面或断开蓝牙不会停水。状态不明确时先核实官方订单，必要时联系学校热水服务方。

## 充值

已登录时点余额下的「去充值」。只想充值时，直接点登录页下方的「只想充值？打开趣智校园小程序」。

支付宝尝试直达充值页，微信尝试打开小程序首页，进入后再点「充值」。付款在趣智校园小程序内完成。先核对小程序主体、学校、本人手机号和金额。

[![点击下载轻沐操作演示，涵盖蓝牙、扫码、开水、停水与充值](docs/images/video.png)](https://github.com/hcst06/QingMu/releases/download/v1.0.0/QingMu-1.0-demo-mobile.mp4)

视频使用应用界面的离线演示数据和合成普通话旁白。[1080p 完整视频](https://github.com/hcst06/QingMu/releases/download/v1.0.0/QingMu-1.0-demo.mp4) · [中文字幕](https://github.com/hcst06/QingMu/releases/download/v1.0.0/QingMu-1.0-demo.srt) · [图文说明 PDF](https://github.com/hcst06/QingMu/releases/download/v1.0.0/QingMu-guide.pdf)

## 安装与核验

轻沐 1.0 的 APK 为 2.33 MiB。未登录的 Android 9 和 15 模拟器分别显示总占用 6.65 MB 和 6.48 MB。实际占用会随系统与数据变化。

```text
SHA-256  f140b26f0fd96865068bf1f75eaf594b5b0c878541016ae695d5e269dc7c1138
```

[权限与数据](docs/privacy.md) · [构建、测试与签名校验](docs/build.md) · [校验文件](https://github.com/hcst06/QingMu/releases/download/v1.0.0/SHA256SUMS.txt)

提交问题时请隐去手机号、验证码、设备码、订单和支付信息。学校服务或扣费问题请直接联系对应热水服务方。

## 开源许可

源码使用 [MIT 许可](LICENSE)。感谢 [LinYu Contributors](LICENSE-LinYu.txt) 提供的上游实现，原始许可同时保留在 APK 的 assets 中。各依赖遵循各自的许可，详见 [Apache 2.0](LICENSE-Apache-2.0.txt)。趣智校园、支付宝和微信等名称及商标归各自权利人所有。
