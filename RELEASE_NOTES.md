# v2.0.9 稳定版本发布说明

- 应用包名：`com.gyu.schedule`
- versionCode：13
- versionName：2.0.9
- 定位：贵阳学院（gyu.edu.cn）强智 jsxsd 教务系统课表 App；**完全自包含、无后端**，登录、验证码识别、课表解析全部打包在 App 内。
- 本版作为长期保存的稳定基线，源码与安装包一并归档。

## 一、这一版包含什么

### 端上直连（v2.0.0 起）
- OkHttp + 本地 CookieJar 维持教务系统会话，会话加密存储；
- 验证码图片端上离线识别（ONNX Runtime Android + ddddocr 模型），识别失败时弹图让人工补输一次；
- jsoup 解析课表表格，本地比对变更并弹提示条 / 通知；WorkManager 后台定时检查。

### 读「培养管理 → 我的课表 → 学期理论课表」（v2.0.7–2.0.8）
- 菜单发现：爬主框架页按关键词匹配「学期理论课表 / 我的课表 / 学生课表查询」，支持 iframe 内层页；
- 上次成功地址本地缓存，下次同步直接命中；失败附试过的地址；
- 开学时间自定义：日历选择并归到那周周一，显示「第一周周一 … · 今天在第 N 周」；可一键「以本周为第 1 周」；首次同步从页面「当前第 X 周」倒推开学日。

### 按真实页面重写解析器（v2.0.9）
基于用户导出的真实 `last_schedule.html`（已作为回归样本入库：`android/app/src/test/resources/gyu_schedule.html`）逐格对照：
- 兼容 `1-5,7-18(周)` 括号夹在数字与「周」之间的周次写法；
- 识别表格 id `timetable`；节次中文数字「第一二节 / 第九十节」转数值；
- 按 `<font title='教师'|'教室'|'周次(节次)'>` 区分字段；跳过 `jxlmc/tzdbh/ktmcstr/bzstr/xsks/wkxx` 等隐藏字段，不串成教师 / 教室；
- 一个格子内多门课结构化切分；同格「详情版 + 简版」重复数据按课名+星期+节次合并，周次取并集；
- 教师去职称后缀（保留「老师」），多人逗号分隔；
- 合并相邻节次新增「周次必须有交集」条件，避免把 13 周 1-2 节、15 周 3-4 节两次独立补课并成假的跨四节块；
- 无学生名时页头安全返回空；无学期下拉框时按当前月份兜底生成学期标签。

## 二、测试状态

单元测试 38 条全绿（Robolectric 与桌面 ONNX 分开跑，避免同进程内存打满）：

| 测试类 | 条数 | 覆盖 |
| --- | --- | --- |
| `TermWeekTest` | 10 | 周次换算、周一归位、日期条、学期标签 |
| `ScheduleParserTest` | 12 | 通用解析规则 |
| `RealSchedulePageTest` | 10 | 真实页面回归：29 门课、教师 / 教室 / 周次、一格三门课拆开、隐藏字段不串位、13/15 周不合并 |
| `ScheduleGridViewTest` | 6 | 网格几何断言 |
| `CaptchaOcrTest` | 单独跑 | 验证码预处理 / 解码 |

## 三、源码范围

入库内容：
- `android/` Kotlin 工程（`app/src/main` 源码、资源、`app/src/test` 测试与回归样本）；
- `backend/` Python 参考实现（仅 `app/` 源码与文档，虚拟环境不入库）；
- 根目录 `README.md`、本发布说明、`.gitignore`。

不入库（见 `.gitignore`）：
- `android/.gradle/`、`android/app/build/` 等构建产物；
- `android/app/keystore/`（调试签名密钥）；
- `backend/.venv/`；
- 根目录 `.apk`（作为 Release 附件单独上传，不进源码提交）；
- `hs_err_pid*.log`、`replay_pid*.log` 等 JVM 日志。

## 四、本地构建

```powershell
$env:JAVA_HOME="D:\android-dev\jdk\jdk-17.0.21.1+2"
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:ANDROID_HOME="D:\android-dev\sdk"
cd D:\Users\Yu\桌面\课表项目\android
& "D:\android-dev\gradle\gradle-8.7\bin\gradle.bat" assembleRelease --no-daemon --max-workers=1
```

产物：`android/app/build/outputs/apk/release/app-release.apk`。

> 说明：工程内调试签名 `app/keystore/debug.jks`（密码 `android`）不入库；源码副本重新出 release 包前需恢复该调试密钥，或换成自己的正式 keystore 并改 `app/build.gradle.kts` 的 `signingConfig`。

## 五、发布归档清单（GitHub）

- 建议仓库名：`gyu-schedule`（默认私有，确认后再公开）；
- 打标签：`v2.0.9`；
- Release 附件：`课表助手-v2.0.9.apk`（41,056,338 字节，versionCode 13 / versionName 2.0.9，debug 签名）；
- 源码快照：本目录排除构建产物后的 zip（`课表助手-v2.0.9-source.zip`）。

## 六、换一台电脑发版（迁移清单）

随包带走的内容：
- `android/` 源码、资源、测试与回归样本；
- `backend/` Python 参考实现（不含虚拟环境）；
- `README.md`、本说明、`.gitignore`；
- `课表助手-v2.0.9.apk`（Release 附件）；
- `android/app/keystore/debug.jks`：**仅为换机器后能重新签调试包而随包带走，不要提交到 GitHub**（`.gitignore` 已排除）。

新电脑前置条件：
1. 网络能访问 `github.com`（直连或代理）；
2. 已装 git，或使用 GitHub Desktop / 网页上传；
3. 已登录 GitHub 账号，或持有一个有 `repo` 权限的 Personal Access Token。

网页方式（不依赖 git）：
1. 解压发布包；
2. 新建仓库 `gyu-schedule`，先保持私有；
3. Add file → upload files，上传 `android/`、`backend/`、`README.md`、`RELEASE_NOTES.md`、`.gitignore`，提交；跳过 `debug.jks`；
4. Releases → Draft a new release：tag `v2.0.9`，标题 `v2.0.9`，说明可粘贴本文件第一、二节；附件上传 `课表助手-v2.0.9.apk`；
5. 核对无误后再把仓库转为公开。

git 方式（可选）：
```powershell
git init
git add .
git commit -m "v2.0.9 稳定版：真实学期理论课表页面解析基线"
git branch -M main
git remote add origin <仓库地址>
git push -u origin main
```
推送完成后到网页上打 `v2.0.9` 标签并上传 APK。
