## 本次更新（v2.1.13）

**去掉「自建更新源」（把自己电脑当更新服务器这条方式）**，其余更新逻辑保持不变。

- 设置页「版本更新」区块不再有「自建更新源」入口，只留「检查更新（GitHub / Gitee）」。
- 删除 `Prefs` 的 `update_self_base` 读写、`UpdateSources.selfHosted()` 以及「先连两次电脑服务器」那段。
- 保留：版本检查 GitHub 优先、失败回落 Gitee 发行版列表（按版本号自己比）；下载仍是 Gitee 附件 / 国内加速镜像 / GitHub 直连并发探速，谁快用谁，失败顺延，大小对不上判失败。
- 状态文案：「下载顺序：Gitee / 国内加速镜像 / GitHub 同时测速，谁快用谁。」

## 下载

- 国内直连（推荐）：https://ghfast.top/https://github.com/dedakes/edu-schedule/releases/download/v2.1.13/course-schedule-v2.1.13.apk
- 备用加速：https://gh-proxy.com/https://github.com/dedakes/edu-schedule/releases/download/v2.1.13/course-schedule-v2.1.13.apk
- 本页附件 `course-schedule-v2.1.13.apk`、`source-v2.1.13.zip`

## 校验

- APK 大小 60,192,148 字节
- SHA-256 `D23CE35A5CD46652A1B56DD2D5A925F0C3C1A661B894DA68EE2145E439CAAC70`
- 源码包 MD5 `B2B778859CEAFC74BE4139D1F7E5A233`

## 自检

- 单元测试 133 例 0 失败 1 跳过（含教师解析回归 3 例）。
- 真机（真我 GT7 / Android 16）覆盖安装：设置页无自建源入口、文案为新措辞、点「检查更新」返回「已是最新版本 v2.1.13」。
- 课表页、教师信息、粘贴源码导入等未改动的逻辑不受影响。

## 说明

- 已下架 v2.1.12（带自建源功能的版本），本版为其收敛版；2.1.11 / 2.1.12 用户可直接覆盖安装。
