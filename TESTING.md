# 真机验收清单（输入统计）

构建环境里没有 ARM 真机，以下项目需要装到手机上逐条过一遍，任何一条不通过优先看对应代码位置。

## 1. 采集是否生效

1. 装好 APK（`org.fcitx.fcitx5.android.scbh.counter`），在系统设置里启用「小企鹅输入法 (SCBH 计数版)」并切换过去；
2. 随便打 20 个字（中文），退格几次，再打几个英文单词；
3. 打开 App →「输入统计」：
   - [ ] 「今日上屏」≈ 20（英文不计入字数，标点按非 ASCII 计入）
   - [ ] 「今日按键」≥ 实际按键次数（退格不回退）
   - [ ] 「分钟级记录」≥ 1
   - [ ] 副标题显示的起始时间是你第一次打字的时间（不是安装时间以外的时间）

   - [ ] **按键明细里能看到字母**（打 `nihao`，明细里就是 `nihao`）
   - [ ] 数字、标点、退格、回车、空格都按顺序出现在明细里

代码位置：`InputCounter.onCommit` / `onKey`；钩子在 `FcitxInputMethodService.commitText`、
`FcitxInputMethodService.forwardKeyEvent`（物理键盘）与
`CommonKeyActionListener`（虚拟键盘，字母被拼音引擎吞掉也能记到）。

## 2. 图表

- [ ] 默认「按天聚合」，组距 1，横向拖动能看到历史，默认贴在最右侧
- [ ] 切「按分钟聚合」，组距输入 5 / 60 / 1440 都正常，横轴出现日期标注
- [ ] 组距输入 0 或 99999 时会被收敛到 1–365（天）/ 1–1440（分钟）
- [ ] 「隐藏 ≤ 0 + 上屏字数」后，全 0 的点消失；切到「按键次数」指标后过滤结果跟着变
- [ ] 阈值 -1 时不再隐藏任何点
- [ ] 「平均线」勾选后有两条线（蓝=字、橙=键），数值贴在左右轴同高度
- [ ] 点「拆分：关」→ 变为「拆分：开」，上屏字数折线变成两条：键盘输入绿色实线、语音输入灰色实线，右侧出现图例
- [ ] 拆分状态下继续按分钟聚合、拖动、阈值过滤都正常；切到「按键次数」时拆分按钮变灰
- [ ] 「星期底色」勾选后，每天底色按星期变化，且半透明不遮数据
- [ ] 深色主题下文字与折线可读

代码位置：`CounterChartView`（绘制）、`CounterFragment.renderChart`（聚合与过滤）。

## 3. 按键明细

- [ ] 点图表任意数据点 → 弹出「X 内按下的键」，内容形如 `21:03  nihaozhongguo`（拼音字母要能看到）
- [ ] 空格记录为一个空格字符，退格记 `BACK`，回车记 `ENTER`，方向键记 ←↑→↓
- [ ] 长按/滑动图表不会误触发点击

代码位置：`CounterFragment.showKeyDetail` + `InputCounter.keyLogRange`。

## 4. 键盘内入口

- [ ] 键盘工具栏「☰ 更多」→ 出现「输入统计」图标
- [ ] 点击后先弹出 Toast（今日：X字/Y键 | 总计：…（起始至今）），随后打开统计页

代码位置：`StatusAreaWindow`（`Counter` 分支）+ `InputCounter.quickSummary`。

## 5. 导出

- [ ] 「导出」→ 系统分享面板出现，能保存到文件管理器
- [ ] 解压 zip：`input_count.txt`（start_iso / total_words / day= 行）、`input_count_raw.txt`（`e=… w=… k=…`）、`input_voice.txt`（`day=… voice_words=…`）、`keylog/YYYYMMDD.txt`、`README.txt`
- [ ] 把 `input_count.txt` + `input_count_raw.txt` 丢进参考仓库的 `plot_input_count.py` 能出图

## 5.1 导入

- [ ] 先「导出」存一份，再「清空」，然后「导入」刚才的 zip → 卡片、图表、按键明细全部恢复
- [ ] 导入前弹确认框（显示天数 / 分钟记录数），取消则不动数据
- [ ] 导入 Rime-input-counter 的原始数据（把 `input_count.txt` / `input_count_raw.txt` / `keylog/` 打成 zip）也能正常导入
- [ ] 导入后继续打字，新数据正常累加

## 6. 清空与备份

- [ ] 「清空」二次确认后卡片归零、图表清空，起始时间重新计时
- [ ] 「设置 → 高级 → 导出用户数据」的 zip 里**不含** `databases/input_counter.db`（统计走统计页的导入导出）
- [ ] 用本版本自己导出的用户数据再导入，**不报 `Array is empty`**（旧版本会崩在这里）
- [ ] 用官方版/SCBH 版导出的备份导入本版本，不报「User data does not match current application」，且导入后统计数字没有被清掉

## 7. 回归（确认没碰坏既有功能）

- [ ] 剪贴板页搜索：点搜索框 → 键盘正常升起、候选词可上屏到搜索框、回车退出
- [ ] 搜索期间打出的文字**不**计入「今日上屏」（sink 生效时不统计）
- [ ] 连续快速打字 1 分钟，键盘输入不卡顿、不掉帧（统计写库在后台线程）
- [ ] 语音输入、剪贴板建议、主题切换、导入导出键盘布局均正常
