# 课表助手 · iOS 网页版

把安卓版的课表搬到 iPhone 上用。不需要 App Store、不需要 Apple 开发者账号、**也不需要登录任何账号**——就是一个网页，用 Safari 打开后加到主屏幕，图标和名字跟普通 App 一样。

## 一、访问地址

开启 GitHub Pages 后，地址是：

- 课表（推荐用这个）：https://dedakes.github.io/edu-schedule/ios/
- 仓库根（会自动跳到 ios）：https://dedakes.github.io/edu-schedule/

如果打开是 404，说明 Pages 还没开：仓库 **Settings → Pages → Build and deployment → Source 选 `Deploy from a branch`，Branch 选 `main`，目录选 `/docs`**，保存后等 1～2 分钟。

## 二、在 iPhone 上用（一次性 3 步）

1. 用 **Safari** 打开上面的地址（别用微信浏览器，它不给加到桌面）。
2. 点底部中间的「分享」按钮 → 向下找到 **「添加到主屏幕」** → 右上角「添加」。
3. 回到桌面，就有一个叫「课表」的图标，点开是全屏的，跟 App 一样（没有地址栏）。

之后即使断网、关机，只要不从桌面删掉，课表一直在。

## 三、关于「不用登录」

- 网页本身 **零账号、零登录、零注册**，没有服务器交互，没有数据上报。
- 课表存在 iPhone 本地（Safari 的 localStorage），跟着这台手机走，苹果也不会同步到 iCloud。
- 唯一需要登录 GitHub 的地方是：**仓库主人自己去开一次 Pages**（上面那个步骤）。开完就再也不用了，用课表的人完全碰不到 GitHub。
- 因为数据只在本地，**换手机 / 清理 Safari 数据 / 删主屏幕图标前，先在设置里「导出 JSON 备份」**，否则课表会没。

## 四、从安卓版把课表搬过来

1. 安卓版：右上角「三个点」→ 导出日历（.ics）。
2. 把这个 .ics 传到 iPhone（微信/隔空提交/邮箱都行）。
3. iPhone 网页版：设置 → 「从 .ics 导入」→ 选那个文件 → 确认替换。

如果安卓版没导出，也可以直接手打几门课，或者先点「看看示例课表」熟悉一下。

## 五、导出到系统日历（带上课提醒）

设置 → 「导出 .ics 到系统日历」→ 弹出分享面板时选「日历」或「存储到文件」再用日历打开。导出的日历和安卓版口径一致：

- 一门课一周一个事件，时间用浮动时间（不跟时区跑）
- SUMMARY / LOCATION / DESCRIPTION（教师：/周次：/节次：）
- 上课前 **15 分钟**提醒（VALARM `-PT15M`）

前提：先在设置里把「开学第一周的周一」填对，不然算不出具体日期。

## 六、更新前端

这个目录是纯静态文件，改完直接推到 `main` 就行，Pages 会自动重新构建。但手机上有 Service Worker 缓存，**改完要把 `sw.js` 里的 `VERSION` 改一下**（比如 `keschedule-ios-1.0.1`），下次打开才会换新。

## 七、目录结构

```
docs/
  .nojekyll            # 关掉 Jekyll，静态文件原样服务
  index.html           # 根地址跳转到 ./ios/
  ios/
    index.html         # 页面骨架
    css/app.css        # 全部样式（浅色/深色）
    js/core.js         # 纯逻辑：日期周次、ICS 读写、课表排版
    js/app.js          # 渲染与交互
    icons/             # 图标
    manifest.webmanifest
    sw.js              # 离线缓存，离线也能打开
```

## 八、已知限制

- **不能直接登教务系统抓课表**：浏览器跨域限制，抓课还得在安卓版里做，导过来。
- **主屏幕图标**：仓库里只放了 SVG，iOS 对 SVG 的 apple-touch-icon 支持不好，可能退化成页面缩略图。想要标致图标，在 GitHub 网页上把 `icons/icon-180.png` 手动拖进 `docs/ios/icons/` 即可（安卓版源码里的同款）。
- **国内访问 github.io 可能偏慢**，首次打开多等几秒；之后有离线缓存，影响不大。
