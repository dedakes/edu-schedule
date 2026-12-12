# 课表助手 · 代码地图（Code Map）

> 版本：2.1.3（结构重构版）
> 目的：一眼看清“哪个功能在哪个文件”，改 bug 时只动一处，不牽连别的模块。
> 本地完整源码见 release 附件 `source-v2.1.3.zip`，本仓库 `android/` 为可编译工程。

## 一、分层总览

```
app/src/main/java/com/gyu/schedule
├── App.kt                    应用入口：主题跟随、通知渠道、后台同步注册
├── data/                     数据模型与本地存储（不含解析、不含界面）
├── parse/                    解析层：网页 / JSON / 网格 → Course
│   └── grid/                 网格课表专用（规则 / 读格子 / 拼课件 / 图片课表）
├── capture/                  抓取链路：后台 WebView + 页面脚本 + dump 分析
├── net/                      会话与同步：登录、Cookie、后台拉课表、检查更新
├── ui/                       界面层（按页面分目录）
│   ├── main/                 课表主页
│   ├── browser/              内置浏览器（登录 / 抓课表入口）
│   ├── auth/                 账号密码登录页
│   ├── settings/             设置页 + 作息时间设置页 + 用户反馈
│   ├── grid/                 课表网格自绘控件
│   ├── guide/                使用向导遮罩
│   └── dialog/               通用的协议 / 验证码 / 更新弹窗
├── work/                     后台任务：上课提醒、开机重排、周期同步
├── ocr/                      验证码识别、图片课表识别
└── util/                     网络状态、通知构建
```

## 二、每个文件干什么

### data/ — 数据与存储
| 文件 | 职责 |
| --- | --- |
| `Models.kt` | `Course`（一门课）、`Schedule`（一周课表）模型 |
| `Timetable.kt` | 作息时间：各节开始时刻、时长、批量设置、`08:00` 这类文本 |
| `TermWeek.kt` | 开学日期 ↔ 第几周换算 |
| `CourseMerger.kt` | 同一格/同名同周课程合并（周次取并集） |
| `Prefs.kt` | 全部本地存储：账号密码（加密）、Cookie、课表缓存、开关类偏好 |

### parse/ — 解析层（两条链路共用出口 `List<Course>`）
| 文件 | 职责 |
| --- | --- |
| `ScheduleParser.kt` | 强智 jsxsd 表格 HTML 解析；也提供 `parseWeeks` / `parseSectionBracket` 给网格解析复用 |
| `JsonScheduleParser.kt` | 接口返回的 JSON 课表解析 |
| `grid/GridScheduleParser.kt` | 网格课表主流程：找表 → 走格子 → 交给 builder |
| `grid/GridRules.kt` | 规则层：节次标签、`第一二节`跨度、星期、日期、周次、字段标签、学期名 |
| `grid/GridCellReader.kt` | 单元格层：`<td>` → 字段行；一格多课切块、周次逗号保护、锚点切分 |
| `grid/GridCourseBuilder.kt` | 装配层：字段行 → `Course`；教师职称剥离、周次文本清洗、区间压缩 |
| `grid/ImageGridAssembler.kt` | 图片课表（截图/纯图）按行列还原成课程 |

### capture/ — 抓取链路
| 文件 | 职责 |
| --- | --- |
| `ScheduleCaptureSession.kt` | 后台隐藏 WebView：加载课表页、重试（3s/6s/10s）、150s 兜底、读不到就换帧 |
| `PageScheduleCapture.kt` | 注入页面的 JS：抓表格结构、点色块收弹窗、枚举 iframe 直链 |
| `DumpAnalysis.kt` | 抓回来的 dump 判定：是不是登录页、有没有课表结构 |

### net/ — 会话与同步
| 文件 | 职责 |
| --- | --- |
| `JwxtSession.kt` | 强智系统 HTTP 会话：登录、Cookie 持久化、拉课表接口 |
| `WebSession.kt` | 网页会话：Cookie 回填 / 清理 |
| `SyncEngine.kt` | 同步总调度：先走后端接口，失败回落到网页抓取，产出 `Success/Failure` |
| `UpdateChecker.kt` | 检查 GitHub 最新 Release，比较版本号（含 `-N` 迭代号） |

### ui/ — 界面层
| 文件 | 职责 |
| --- | --- |
| `main/MainActivity.kt` | 课表主页：周切换、当前周提示、隐藏周末、主题、菜单、抓取编排 |
| `main/CourseDetailDialog.kt` | 点卡片弹出的课程详情（时间/周次/教师/地点） |
| `browser/WebLoginActivity.kt` | 内置浏览器：网址/校名合并搜索、账号预存、悬浮球“抓课表”、浏览器模式 |
| `auth/LoginActivity.kt` | 直连教务系统的账号密码登录 + 验证码 |
| `settings/SettingsActivity.kt` | 设置页：账号、开学日期、自动同步、提醒、作息时间入口、用户反馈 |
| `settings/TimetableTimeActivity.kt` | 作息时间：先批量设上课/课间时长，再逐节微调 |
| `settings/FeedbackMail.kt` | 用户反馈：收件地址常量、主题/正文拼装、mailto 意图（地址只在此文件，界面不显示） |
| `settings/FeedbackDialog.kt` | 用户反馈弹窗；没有邮件 App 时降级为复制正文 |
| `grid/ScheduleGridView.kt` | 自绘课表：网格线、卡片、冲突课程竖排、周末显隐、节次时间列 |
| `guide/GuideOverlay.kt` | 使用向导：高亮区域 + 压暗遮罩 + 上一步/下一步/跳过 |
| `dialog/AgreementDialog.kt` | 首次启动的用户协议 |
| `dialog/CaptchaDialog.kt` | 验证码输入 + 图片刷新 |
| `dialog/UpdateDialog.kt` | 新版本提示、下载、拉起安装器 |

### work/ — 后台提醒
| 文件 | 职责 |
| --- | --- |
| `LessonReminder.kt` | 排课前一节课的闹钟（提前 N 分钟），上课中转“上课中” |
| `LessonAlarmReceiver.kt` | 闹钟到点：发通知 / 更新通知文案 |
| `BootReceiver.kt` | 开机、覆盖安装后重排未来提醒 |
| `SyncWorker.kt` | WorkManager 周期同步（按设置的间隔） |

### ocr/ — 识别
| 文件 | 职责 |
| --- | --- |
| `CaptchaOcr.kt` | 验证码识别（本地模型 + 字符集） |
| `ScheduleOcr.kt` | 图片课表识别入口（截图 → ImageGridAssembler） |

## 三、改 bug 快速索引

| 现象 | 先看这里 |
| --- | --- |
| 课程漏抓 / 周次不全 / 地点丢失 | `parse/grid/GridCellReader.kt`、`GridCourseBuilder.kt` |
| 卡片画在错误的节次 / 星期错列 | `parse/grid/GridScheduleParser.kt`、`GridRules.kt` |
| 抓取一直超时 / 抓到登录页 | `capture/ScheduleCaptureSession.kt`、`DumpAnalysis.kt` |
| 登录后不跳转 / Cookie 失效 | `net/JwxtSession.kt`、`net/WebSession.kt` |
| 后台同步把网页抓取结果覆盖 | `net/SyncEngine.kt`、`data/Prefs.kt` |
| 卡片显示、网格线、周末、冲突课程 | `ui/grid/ScheduleGridView.kt` |
| 当前周提示 / 跳转当前周 / 主题 | `ui/main/MainActivity.kt` |
| 通知时间不对 / 不发通知 | `work/LessonReminder.kt`、`data/Timetable.kt` |
| 用户反馈发不出 / 收件人为空 | `ui/settings/FeedbackMail.kt`（常量与 mailto）、`AndroidManifest.xml` 的 `<queries>` |
| 版本号比较、更新弹窗 | `net/UpdateChecker.kt`、`ui/dialog/UpdateDialog.kt` |

## 四、两条抓取链路（不要互相牺牲）

1. **后端接口链路**：`JwxtSession` 登录 → 缓存 Cookie → 直接请求课表接口 → `ScheduleParser` / `JsonScheduleParser` 解析。
   适合强智 jsxsd 系统，快、无界面。
2. **网页抓取链路**：`WebLoginActivity` 用户登录 → `ScheduleCaptureSession` 后台 WebView 加载课表页 → `PageScheduleCapture` 注入脚本抓 DOM → `GridScheduleParser` 解析。
   适合非强智系统、只能看 DOM 的学校。

`SyncEngine` 负责“先试接口，不行再抓网页”，两条链路的解析结果都归一成 `List<Course>`，互不依赖。

## 五、约定

- 解析层不碰 Android API（`GridRules` / `GridCellReader` / `GridCourseBuilder` 都是纯函数逻辑），方便单测。
- 界面层不写解析规则，只调用 `parse/`。
- 新增学校适配：优先在 `parse/grid/` 加规则，不动界面。
- 单测：`app/src/test/java/com/gyu/schedule/`（76 例），网格解析用真实页面文本做回归。

## 六、后端参考实现（`源码/backend/`）

App 完全在手机端干活，**不依赖后端**；这份 Python 实现只作协议对照与离线调试用：

| 文件 | 职责 |
| --- | --- |
| `app/main.py` | FastAPI：`POST /api/schedule`、`POST /api/debug/dump` |
| `app/jwxt.py` | 强智 jsxsd 客户端：Cookie、验证码、登录、拉课表、变更比对 |
| `app/parser.py` | 课表 HTML 解析（与 App 的 `parse/ScheduleParser.kt` 同一套规则） |
| `app/captcha_ocr.py` | 验证码识别（ddddocr，失败降级为手动输入） |
| `app/config.py` | 环境变量配置（不绑定学校） |
| `app/mdns.py` | 局域网 `_schedule._tcp` 广播 |
| `tools/diag.py` | 命令行诊断：跑登录流程、存原始页面 |
