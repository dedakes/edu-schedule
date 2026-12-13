# 课表助手（Android）

一个会**每次打开就回教务系统核对课表**的安卓课表 App：发现调课、换教室、补课就提示你，而不是只导入一次。

当前版本 **v2.1.13**（versionCode 48，包名 `com.dedakes.schedule`）。

## 它做什么

- 每次打开、以及后台定时（默认 6 小时）都会重新读一遍课表，逐门课比对课程名 / 星期 / 节次 / 周次 / 教师 / 地点，有变化就弹提示条 + 发通知；
- 按周次显示，可左右切换周次，自动定位到「现在第几周」；
- 支持两种入口：教务系统接口直连（jsxsd 门户那类），以及内置浏览器打开课表页后抓取 DOM（其它系统）；
- 抓不到自动登录时，可以「粘贴源码导入」：把课表页另存为 HTML 直接贴进来，照样出课表；
- 导出 ICS 日历文件，可以导进系统日历；
- 首次使用有使用向导，介绍课表页与设置页的各块功能。

登录、验证码识别、解析全部在手机本地完成，不需要电脑，也没有中间服务器。

## 下载与安装

- GitHub Releases：<https://github.com/dedakes/edu-schedule/releases/latest>
- Gitee 发行版（国内）：<https://gitee.com/dedakes/edu-schedule/releases>
- 国内加速直链：<https://ghfast.top/https://github.com/dedakes/edu-schedule/releases/latest/download/course-schedule-v2.1.13.apk>

装的时候允许「安装未知来源应用」。同包名同签名可以直接覆盖升级；卸载会清掉本地账号与课表。

**App 内的更新**（2.1.13 起）：Gitee 附件 / 国内加速镜像 / GitHub 直连同时测速，谁快用谁，失败自动换下一条。

## 隐私

- 学号密码只存在手机本地（`EncryptedSharedPreferences`，AES-256），会话 Cookie 也加密保存；
- 验证码识别完全离线（ONNX Runtime + 本地模型），图片不出手机；
- 程序只读取你自己的课表，不修改教务系统里的任何数据；
- 检查更新只读取公开的版本号，不发送学号、密码或设备信息；
- 「用户反馈」会把填写的内容和可选日志发到开发者邮箱，其中可能含学号与课表，仅用于排查问题。

## 使用边界与免责

这个项目的定位是**个人查看自己的课表**，请在授权范围内使用：

- 仅用于**本人账号、本人课表**，不要用它登录或查询他人的账号；
- 不提供、也不接受「代登录」「代抓课表」这类云端服务，本仓库不含任何服务器端代抓逻辑；
- 不存储、不外传任何账号、密码与课表数据；
- 请遵守你所在学校与教务系统服务商的使用规定，不要用于高频轮询、批量请求或任何干扰系统正常运行的行为；
- 不以「破解 / 绕过验证码」为用途或卖点。验证码识别在这里只是为了让**你自己**少输几次码，失败时会退回手动输入。

软件按「现状」提供，不附带任何明示或暗示担保。因使用本软件产生的账号风险、数据风险或与学校、教务系统服务商的纠纷，由使用者自行承担；作者不对任何间接损失负责。若不接受以上约定，请不要安装或使用。

## 兼容性

- 安卓 7.0（minSdk 24）及以上，arm64-v8a / armeabi-v7a；
- jsxsd 门户类教务系统（路径形如 `/jsxsd/...`）适配最好；其它系统走内置浏览器抓取或粘贴源码导入。

## 开源许可

本项目以 **Apache License 2.0** 发布，详见 `LICENSE`；第三方组件与许可见 `NOTICE`。使用 Apache-2.0 不代表授权使用任何学校的名称、校徽或教务系统服务商的商标。

主要第三方组件：

| 组件 | 许可 |
| --- | --- |
| OkHttp | Apache-2.0 |
| jsoup | MIT |
| ONNX Runtime (Android) | MIT |
| AndroidX / Material Components | Apache-2.0 |
| Kotlin / kotlinx-coroutines | Apache-2.0 |
| 验证码识别模型（基于 ddddocr 导出的 ONNX 模型） | MIT（版权归其原作者） |

## 二次开发

源码不放在仓库里（仓库副本会过期），请到 Releases 下载 `source-v2.1.13.zip`，解压出来的 `android/` 就是完整工程（不含签名密钥，已附 LICENSE / NOTICE）。

- 改解析规则：`app/src/main/java/com/dedakes/schedule/parse/`；
- 改抓取链路：`capture/`（后台 WebView + 注入脚本）与 `net/`；
- 改界面：`ui/`，按页面分目录；
- 跑单测：

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest
```

- 出包：

```powershell
cd android
$env:JAVA_HOME="<你的 JDK 17>"
$env:ANDROID_HOME="<你的 Android SDK>"
gradle :app:assembleRelease
```

产物在 `app/build/outputs/apk/release/`。

> 发版前请把 `app/build.gradle.kts` 里的签名换成你自己的 release keystore，并且**不要把 keystore 和密码提交到仓库或打进源码包**。历史发布包用的是工程内调试签名，仅为方便自建；正式分发建议换成独立密钥（换签名后旧版本无法覆盖安装，需要提示用户卸载重装）。

## 反馈

仓库 Issues 或 App 内「设置 → 用户反馈」。提交日志前请先确认其中没有学号、姓名等个人信息。
