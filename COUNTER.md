# 输入统计（Input Counter）

这是本分支（`fcitx5-android-bibi-keyboard-scbh-counter`）新增的功能：给输入法加上和小狼毫
输入统计模块 [Rime-input-counter](https://github.com/Enoogo/Rime-input-counter) 等价的
「上屏字数 / 按键次数」统计，包括分钟级数据、按键明细与两档聚合图表。

- 包名：`org.fcitx.fcitx5.android.scbh.counter`
- 版本：`1.0.1-counter`（versionCode `1012`，arm64-v8a）
- 统计实现完全不依赖 Rime / Lua：直接挂在 fcitx5-android 的文本上屏与按键事件上，
  因此**任何输入法引擎（拼音、双拼、五笔、英文…）都统计得到**。

---

## 1. 功能对照表

| Rime-input-counter 的功能 | 本实现的对应位置 | 说明 |
|---|---|---|
| 累计上屏字数 / 按键数 | 统计页顶部卡片「累计上屏 / 累计按键」 | 与 `input_count.txt` 的 `total_words/total_keys` 同口径 |
| 今日字数 / 按键 | 卡片「今日上屏 / 今日按键」 | 与 `ii` 弹窗的「今日」一致 |
| 记录起始时间 | 页面副标题「自 yyyy-MM-dd HH:mm:ss 起统计」 | 对应 `start_iso` |
| 按天历史（`day=` 行） | 卡片「记录天数」+「每日明细」表 | 日期后附星期 |
| 日均上屏 / 日均按键 | 卡片「日均上屏 / 日均按键」 | 按有记录的天数平均 |
| 单日最高 | 卡片「单日最高」 | 上屏字数最高的一天 |
| 分钟级原始数据（`input_count_raw.txt`） | 数据库 `minute_stat` 表 +「按分钟聚合」图表 | 每有一分钟输入就有一行 |
| 按天聚合图表，组距 1–365 天可输入 | 「按天聚合」+ 组距输入框 | 分组按自然日对齐 |
| 按分钟聚合图表，组距 1–1440 分钟可输入 | 「按分钟聚合」+ 组距输入框 | 每天 0:00 一定是分组起点 |
| 峰值（字 / 键各自的最高值 + 时间） | 图表上方「最高：X 字（时间）／Y 键（时间）」 | 并列时取最近的一次 |
| 平均线（字 / 键各一条，可关） | 「平均线」勾选框 | 按当前显示的数据计算（被阈值隐藏的点不参与） |
| 隐藏 [x] 及以下的数据点，指标可切换 | 「隐藏 ≤ [ ] [上屏字数/按键次数]」 | `0` = 隐藏 0 值，`-1` = 不隐藏 |
| 星期底色 | 「星期底色」勾选框 | 周日…周六 7 色半透明底 |
| 横轴日期标注、不与刻度重叠 | 图表底部日期 + 自动避让 | 放不下就跳过，左侧固定显示当前日期 |
| 按键明细（`keylog/YYYYMMDD.txt`） | 点击图表任意数据点 → 弹出该时段的按键序列 | 字母小写、空格为空格、功能键大写简称、方向键 ←↑→↓；**在按键源头采集，拼音引擎吞掉的字母也能记到** |
| 上屏字数拆分（本分支扩展） | 「拆分：开/关」按钮 | 键盘输入绿色实线、语音输入灰色实线，两条线共用左轴；注：语音只统计内置语音（长按空格）通道 |
| 统计导入（本分支扩展） | 统计页「导入」 | 支持本分支导出包，也兼容 Rime-input-counter 的 `input_count.txt` / `input_count_raw.txt` / `keylog/` |
| 键盘内快速查看（`ii` 弹窗） | 键盘工具栏「☰ 更多」→「输入统计」 | 先弹 Toast 摘要（今日 / 总计 / 起始日期），再进入完整统计页 |
| 导出数据给 Python/PowerShell 脚本画图 | 统计页「导出」→ 生成 zip → 分享 | zip 内含 `input_count.txt`、`input_count_raw.txt`、`keylog/*`、`README.txt` |
| 每日统计查看 | 「每日明细」列表 | 最多显示最近 400 天 |

## 2. 统计口径（与参考实现一致）

- **上屏字数**：一次上屏文本里所有**非 ASCII 字符**（汉字、全角标点…）的个数。
  参考实现用 UTF-8 续字节计数，效果等价；纯英文输入不计字数（但计按键）。
- **按键次数**：每按下一次键 +1，虚拟键盘与物理键盘都算，修饰键（Shift/Ctrl…）也算；
  退格**不回退**已计的按键数（参考实现「按了就算」）。
- **按键明细的采集点**：虚拟键盘在 `CommonKeyActionListener`（按键动作一产生就记），
  物理键盘在 `FcitxInputMethodService.forwardKeyEvent`。不再挂在 fcitx 的**输出**事件上——
  拼音引擎会把字母键吃掉、不吐 KeyEvent，之前只能记到退格 / 回车 / 数字。
- **语音字数**：`commitText(text, source = VOICE)` 计入 `vw` 列，键盘输入字数 = `w - vw`。
- 剪贴板搜索框等内部消费的文本不计入字数；用键盘打字则照常计按键。

## 3. 数据存放

| 位置 | 内容 |
|---|---|
| `databases/input_counter.db` | 全部统计（表 `total` / `day_stat` / `minute_stat` / `key_log` / `meta`，v2 起带 `vw` 语音字数） |
| 「输入统计」页 →「导出 / 导入」 | 统计数据的唯一备份通道（zip：`input_count.txt` / `input_count_raw.txt` / `input_voice.txt` / `keylog/`） |
| 应用「设置 → 高级 → 导出用户数据」 | **不再包含**统计库（导入时也会跳过），避免两套备份互相覆盖 |

写入策略：内存聚合 + 每 5 秒由**后台单线程**批量落库；按键路径只有字符串拼接和一次
`HashMap` 查表，不碰数据库，打字不会因为统计掉帧。
进程被系统杀掉最多丢 5 秒的数据。

数据库版本 2：`total` / `day_stat` / `minute_stat` 增加 `vw`（其中语音字数）列，
v1 老库在 `onUpgrade` 里 `ALTER TABLE` 迁移，历史数据视为全部来自键盘。

跨版本导入：`UserDataManager.basePackageName()` 已把 `.scbh.counter` 视作同一家族后缀，
所以**官方版 / SCBH 版 / 本计数版**的备份可以互导。

## 4. 源码位置

```
app/src/main/java/org/fcitx/fcitx5/android/
├── data/counter/               统计内核
│   ├── CounterDb.kt            SQLite 表结构与读写
│   ├── InputCounter.kt         采集入口（onCommit / onKey）、聚合落库、快照、口径
│   ├── CounterModels.kt        日 / 分钟 / 快照数据类
│   ├── CounterExporter.kt      导出为参考实现兼容的 zip
│   ├── CounterImporter.kt      导入 zip（本分支格式 + 参考实现格式）
│   └── KeyName.kt              按键命名（对齐 keylog.lua）
├── ui/main/counter/
│   ├── CounterFragment.kt      统计页（卡片 / 图表 / 明细 / 导入 / 导出）
│   └── CounterChartView.kt     自绘折线图（双轴、平均线、星期底色、点击取点、语音/键盘拆分）
├── input/FcitxInputMethodService.kt   ← 挂钩：commitText() 计字数、forwardKeyEvent() 计物理按键
├── input/keyboard/CommonKeyActionListener.kt  ← 挂钩：虚拟键盘按键动作
└── input/status/StatusAreaWindow.kt   ← 键盘工具栏里的「输入统计」入口
```

数据库版本 2；如需扩展字段，请在 `CounterDb.onUpgrade` 里迁移，不要重建表。

## 5. 构建

```bash
# 需要的环境（与上游一致）
JDK 21 / Android SDK: platform-36, build-tools 36.1.0, ndk 28.0.13004108, cmake 3.31.6
系统依赖：extra-cmake-modules, gettext, pkg-config

# 本版本必须应用 native/ 下的引擎补丁。以下命令下载并打补丁。
bash fetch-native-deps.sh

# 下载位置
lib/fcitx5/src/main/cpp/fcitx5                    fcitx/fcitx5
lib/fcitx5/src/main/cpp/prebuilt                  fcitx5-android/prebuilt
lib/libime/src/main/cpp/libime                    fcitx/libime
lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons   fcitx/fcitx5-chinese-addons
lib/fcitx5-lua/src/main/cpp/fcitx5-lua            fcitx/fcitx5-lua

bash gradlew :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

`gradle.properties` 里 `buildABI=arm64-v8a` 只编 arm64；要出多架构包就删掉这一行
（编译时间会长很多）。

## 6. 已知限制

- 统计页的分钟级图表点数是有限的：数据库一次最多读 30 万条分钟记录（约 208 天连续输入），
  超过后只显示最近的部分。
- 「每日明细」最多渲染 400 行，超出部分请看导出的 `input_count.txt`。
- 图表的「隐藏阈值」采用**压缩横轴**的显示方式（被隐藏的点不占位置），
  与参考实现的「只把不为 0 的数据按时间顺序画出来」一致。
- 语音/键盘拆分只统计走 `FcitxInputMethodService.commitText` 的语音通道（本分支内置的
  「长按空格 → 言犀」）；如果用的是外部语音输入法 App（第三方 IME），文字不经过本输入法，
  无法统计。
- 「设置 → 高级 → 导出用户数据」不再包含统计；换机时请分别备份用户数据与统计。
- 本构建来自无真机环境：UI 行为经过代码走查，仍建议按 `TESTING.md` 的清单在真机上过一遍。
