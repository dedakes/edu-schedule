# Android 客户端（v2.0.9，直连教务系统）

Kotlin + 原生 View，无 Compose。**不需要任何后端/服务器**：登录教务系统、识别验证码、
解析课表、比对变更全部在手机里完成。

## 环境

- JDK 17
- Android SDK Platform 34 + Build-Tools 34.0.0
- Gradle 8.7（工程自带 wrapper，首次构建从腾讯镜像下载）

`local.properties` 里的 `sdk.dir` 指向你的 SDK 路径（换电脑要改）。
工程放在中文路径下时，依赖 `gradle.properties` 的 `android.overridePathCheck=true` 才能编译。

## 构建

```powershell
cd android
$env:JAVA_HOME="D:\android-dev\jdk\jdk-17.0.21.1+2"
$env:ANDROID_HOME="D:\android-dev\sdk"
D:\android-dev\gradle\gradle-8.7\bin\gradle.bat assembleRelease --no-daemon --max-workers=2
```

产物：`app/build/outputs/apk/release/app-release.apk`（约 39MB，含 12.97MB 识别模型）

## 单元测试

```powershell
.\gradlew.bat testDebugUnitTest
```

含三组测试：

- `ScheduleParserTest`：用典型强智课表 HTML 验证周次解析、表格列映射、一格多课拆分、
  以及"同一门课被拆成相邻两行"是否合并；
- `ScheduleGridViewTest`（Robolectric）：在电脑上实例化真实的 `ScheduleGridView`，测量、布局、
  取到每个课程块落位的矩形，断言"第 5 节 + 第 6 节同一门课只出现一个块且跨两节高"、
  "不同课不会粘在一起"、"上午下午同名课不合并"；
- `CaptchaOcrTest`：用一张真实验证码走完整识别链路（桌面版 ONNX Runtime 跑同一个模型），
  结果必须等于 ddddocr 的识别结果（`v8cv`），用来确认端上预处理/CTC 解码没错。

> 中文路径下 Gradle 的测试运行器会找不到测试类（ClassNotFoundException），
> 跑单测请把工程复制到纯英文路径（如 `C:\coursetest`）再跑。
>
> Robolectric 与 ONNX 同进程跑容易把这台机器的内存打满（会 malloc 失败），建议分开跑：
>
> ```powershell
> .\gradlew.bat testDebugUnitTest --tests "com.gyu.schedule.ui.*" --tests "com.gyu.schedule.net.*"
> .\gradlew.bat testDebugUnitTest --tests "com.gyu.schedule.ocr.*"
> ```

## 关键文件

| 文件 | 作用 |
| --- | --- |
| `MainActivity.kt` | 课表页：进入自动同步、周次切换、变更提示、课程详情 |
| `LoginActivity.kt` | 首次登录（登录成功才保存账号） |
| `SettingsActivity.kt` | 网络状态、开学日期、后台检查间隔、导出课表原始页面 |
| `net/JwxtSession.kt` | 教务系统登录（base64 encoded 表单）、验证码取图、抓课表、Cookie 持久化 |
| `net/ScheduleParser.kt` | jsoup 解析课表表格 → 课程列表（周次/节次/教师/地点识别规则） |
| `data/CourseMerger.kt` | 课程块合并：同名课程相邻节次自适应合并成一整块（教师/教室/周次写法不同也合并） |
| `net/SyncEngine.kt` | 同步编排：复用会话 → 自动登录（OCR 验证码，最多 3 次）→ 抓取 → 变更比对 → 缓存 |
| `ocr/CaptchaOcr.kt` | ONNX Runtime 跑 ddddocr 的 `common_old.onnx`，灰度+归一化+CTC 解码 |
| `ui/ScheduleGridView.kt` | 自绘课表网格（按周次过滤、课程块配色、点击） |
| `data/Prefs.kt` | 账号密码（EncryptedSharedPreferences）、会话 Cookie、课表缓存 |
| `work/SyncWorker.kt` | WorkManager 定时检查 + 通知（仅在联网时跑） |

## 模型与字符集

`app/src/main/assets/`：

- `captcha_model.onnx`：ddddocr `common_old.onnx`（输入 `(1,1,64,W)` 灰度、输出 `(T,1,8210)` 打分）
- `captcha_charset.json`：`CHARSET_OLD` 字符表，索引 0 是 blank

换模型时这两个文件一起换，并保持同样的输入输出形状。

## 签名

`app/build.gradle.kts` 里 release 用的是工程自带的调试签名（密码 `android`），
方便直接安装体验。要上架请生成自己的 keystore 并替换 `signingConfigs`。
