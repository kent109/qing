# 设置页每个 item 左侧新增带圆形背景的图标

taskId：`FEAT-20261213-02-settings-item-icons`

mode: lite

## 背景与目标

设置页（`SettingsActivity`）当前每个 item 行左侧只有标题与摘要文本，缺少视觉标识，14 个 item 只能靠文字区分，扫读效率低。需求方已在 `app/android/app/src/main/res/drawable/` 新增 14 张 24dp vector 图标（文件名与 item 一一对应），希望把图标挂到每个 item 左侧，并给每个图标套一个圆形背景、各 item 使用不同的填充色，使设置页具备清晰的视觉分组与辨识度。

目标：在不改变设置页现有结构、交互与文案的前提下，为 14 个 item 的左侧增加「圆形背景 + 图标」的固定视觉位，图标尺寸适中、配色和谐且可随日夜间主题切换。

## 范围

本次变更允许触碰的路径前缀（`review_gate.py` 按此做 SCOPE-OUT-OF-BOUNDS 前缀匹配）：

- `app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt` — `SettingItem` 数据类新增图标与背景色字段，`createSettingItem()` 绑定图标与圆形背景，`setupSettingsItems()` 为 14 个 item 指定图标与填充色
- `app/android/app/src/main/res/layout/item_setting.xml` — 根 LinearLayout 左侧新增一个 ImageView 作为图标位（含圆形背景引用），置于标题容器之前
- `app/android/app/src/main/res/drawable/` — 新增圆形背景 drawable 资源（如 `bg_setting_icon.xml` 及按色索引的 `bg_setting_icon_1..14.xml` 或等价实现）；并用 `<group>` 缩放 14 张设置图标（`ic_*_setting.xml`），使图标视觉尺寸明显变小
- `app/android/app/src/main/res/values/colors.xml` — 新增设置项图标圆形背景的填充色资源（14 色，日间）
- `app/android/app/src/main/res/values-night/colors.xml` — 新增同名填充色资源（夜间），保证日夜间均有适配

## 非目标

- 非目标：不修改 `app/backend/**`、`app/frontend/**`、`.harness/**`。
- 非目标：不改动 14 张图标本体的 pathData / fillColor（仅用 `<group>` 缩放整体，不改图案与颜色）。
- 非目标：不修改设置页既有 item 的标题、摘要、点击行为、Switch 行为、分组结构与分割线逻辑。
- 非目标：不改动 `item_setting.xml` 中标题容器、SwitchMaterial、箭头 ImageView 的既有布局与可见性规则。
- 非目标：不新增 Activity / Fragment / 布局文件，不引入新的第三方依赖。
- 非目标：不修改其他页面（播放、歌词、均衡器等）的列表项样式。

## 功能需求（EARS）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-SET-001 | Ubiquitous | The settings item row layout shall contain an icon view positioned to the left of the title/summary container. | must |
| REQ-SET-002 | Ubiquitous | The settings screen shall display exactly one icon per setting item, and the icon resource of each item shall match the drawable file whose name corresponds to that item's key. | must |
| REQ-SET-003 | Ubiquitous | Each item's icon shall be rendered on top of a circular background. | must |
| REQ-SET-004 | Ubiquitous | The circular background fill color of each item shall be distinct from every other item's fill color. | must |
| REQ-SET-005 | Ubiquitous | The icon shall be sized to fit within the circular background with padding, and the icon's intrinsic 24dp artwork shall remain legible. | must |
| REQ-SET-006 | State-driven | WHILE the device is in dark theme, the settings item icons shall use the night-mode fill colors defined in `values-night/colors.xml`. | must |
| REQ-SET-007 | Ubiquitous | The settings screen shall keep the existing 14 items, their order, titles, summaries, chevrons, and switch behavior unchanged. | must |
| REQ-SET-008 | Unwanted | IF a setting item has no assigned icon resource, THEN the icon view shall be hidden (GONE) and the row layout shall not shift or break. | must |

## 验收标准（必须可执行）

- [ ] AC1（布局含图标位）：断言 `item_setting.xml` 中存在 id 为 `ivSettingIcon` 的 ImageView，且其 `android:background` 引用 `@drawable/bg_setting_icon`，且该 ImageView 在文档顺序上位于 `tvTitle` 所在容器之前。验证：`python -c "import re,pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/item_setting.xml').read_text(encoding='utf-8'); assert 'ivSettingIcon' in s; assert '@drawable/bg_setting_icon' in s; assert s.index('ivSettingIcon') < s.index('tvTitle')"`
- [ ] AC2（14 个图标全部被引用）：断言 `SettingsActivity.kt` 中 14 个 `ic_*_setting` drawable 均被引用（每个至少出现一次 `R.drawable.ic_*_setting`）。验证：`python -c "import re,pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt').read_text(encoding='utf-8'); names=['ic_equalizer_setting','ic_lyrics_setting','ic_theme_setting','ic_filter_setting','ic_language_setting','ic_clean_setting','ic_update_setting','ic_version_setting','ic_share_setting','ic_feedback_setting','ic_manual_setting','ic_privacy_setting','ic_agreement_setting','ic_permission_setting']; miss=[n for n in names if ('R.drawable.'+n) not in s]; assert not miss, miss"`
- [ ] AC3（每个 item 指定了图标与背景色）：断言 `SettingsActivity.kt` 中 14 个 item 的 `SettingItem(...)` 构造均带有非空 `iconRes` 与非空 `iconBgColor` 实参（按 key 计数 14）。验证：`python -c "import re,pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt').read_text(encoding='utf-8'); keys=['equalizer','lyrics','theme_style','scan_filter','language','clear_cache','auto_update','version','share','feedback','manual','about','user_agreement','permission_list']; blocks=re.findall(r'key\s*=\s*\"([^\"]+)\"[\s\S]*?SettingItem', s); assert len(blocks)>=14, len(blocks); assert s.count('iconRes')>=14 and s.count('iconBgColor')>=14, (s.count('iconRes'),s.count('iconBgColor'))"`
- [ ] AC4（圆形背景资源存在且为 oval）：断言 `app/android/app/src/main/res/drawable/bg_setting_icon.xml` 存在且包含 `android:shape="oval"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/drawable/bg_setting_icon.xml').read_text(encoding='utf-8'); assert 'oval' in s"`
- [ ] AC5（14 个填充色互不相同）：断言 `values/colors.xml` 与 `values-night/colors.xml` 中设置项图标背景色资源名集合相同，且日间 14 个色值两两不同。验证：`python -c "import re,pathlib; d=pathlib.Path('app/android/app/src/main/res/values/colors.xml').read_text(encoding='utf-8'); n=pathlib.Path('app/android/app/src/main/res/values-night/colors.xml').read_text(encoding='utf-8'); names=set(re.findall(r'<color name=\"(setting_icon_bg_\d+)\">',d)); assert len(names)==14, names; vals=[re.search(r'<color name=\"setting_icon_bg_%d\">([^<]+)</color>'%i,d).group(1) for i in range(1,15)]; assert len(set(vals))==14, vals; assert names==set(re.findall(r'<color name=\"(setting_icon_bg_\d+)\">',n))"`
- [ ] AC6（图标尺寸适中且等比缩放）：断言 `item_setting.xml` 中 `ivSettingIcon` 的 `layout_width` 与 `layout_height` 均等于 `32dp`（圆形背景直径），且 `android:padding` 等于 `6dp`（图标有效显示区 20dp）；并断言 14 张 `ic_*_setting.xml` 的 `android:width` 与 `android:height` 均等于 `24dp`（viewport 保持原值不变），且均含 `<group` 且 `android:scaleX` 与 `android:scaleY` 均等于 `0.85`，`android:pivotX`/`android:pivotY` 均为 `512`（viewport 中心，居中缩放不偏移）。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/item_setting.xml').read_text(encoding='utf-8'); blk=re.search(r'ivSettingIcon[\s\S]*?/>',s).group(0); assert '32dp' in blk and '6dp' in blk, blk; import glob; fs=glob.glob('app/android/app/src/main/res/drawable/ic_*_setting.xml'); assert len(fs)==14, len(fs); [(_ for _ in ()).throw(AssertionError(f)) for f in fs if not (lambda t: re.search(r'android:width=\"([^\"]+)\"',t).group(1)=='24dp' and re.search(r'android:height=\"([^\"]+)\"',t).group(1)=='24dp' and '<group' in t and re.search(r'scaleX=\"([^\"]+)\"',t).group(1)=='0.85' and re.search(r'scaleY=\"([^\"]+)\"',t).group(1)=='0.85' and re.search(r'pivotX=\"([^\"]+)\"',t).group(1)=='512' and re.search(r'pivotY=\"([^\"]+)\"',t).group(1)=='512')(pathlib.Path(f).read_text(encoding='utf-8'))]"`
- [ ] AC7（编译通过）：在 `app/android` 执行 `gradle app:compileDebugKotlin`，退出码等于 `0`。验证：`gradle app:compileDebugKotlin; echo "exit=$LASTEXITCODE"`
- [ ] AC8（完整构建通过）：在 `app/android` 执行 `gradle app:assembleDebug`，退出码等于 `0`，且 `app/build/outputs/apk/debug/` 下存在 APK 文件（项目自定义命名 `Qing_debug_<versionName>.apk`，当前为 `Qing_debug_1.0.0.apk`）。验证：`gradle app:assembleDebug; echo "exit=$LASTEXITCODE"; Get-ChildItem -Recurse app/build/outputs/apk -Filter *.apk`
- [ ] AC9（既有 item 结构不变）：断言 `SettingsActivity.kt` 仍含 14 个 `key = "..."` 的 SettingItem 构造，且既有 key 集合与变更前一致。验证：`python -c "import re,pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt').read_text(encoding='utf-8'); keys=set(re.findall(r'key\s*=\s*\"([^\"]+)\"',s)); exp={'equalizer','lyrics','theme_style','scan_filter','language','clear_cache','auto_update','version','share','feedback','manual','about','user_agreement','permission_list'}; assert keys==exp, keys^exp"`

## 非功能需求

| category | target |
|---|---|
| 视觉一致性 | 14 个圆形背景直径统一为 32dp；14 张 vector 的 `android:width`/`android:height` 统一为 24dp（viewport 保持各自原值），经 `<group>` 统一等比缩放 0.85（pivot 512,512，居中不偏移）后有效图案约 20.4dp，布局 padding 6dp 使有效显示区 20dp，与设置页 56dp 行高协调；线条随比例变细属等比缩放固有结果，图案不变形、不偏移、大小一致 |
| 主题适配 | 日间/夜间分别使用 `values/colors.xml`、`values-night/colors.xml` 中的同名色资源，切换主题后图标背景色随之变化 |
| 可维护性 | 图标与填充色通过 `SettingItem` 数据类字段集中声明，新增 item 时只需补字段，不散落硬编码 |
| 性能 | 不引入运行时图片解码；全部使用 vector drawable + shape drawable，无额外依赖 |
| 兼容性 | minSdk 30 / targetSdk 37 下 `shape="oval"`、`CardView`、ViewBinding 行为不变 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | [假设] 圆形背景实现为 `shape android:shape="oval"` 的 drawable 资源（如 `bg_setting_icon.xml`），通过 `ivSettingIcon` 的 `android:background` 引用，填充色由代码按 item 设置 `setBackgroundResource`/tint 或按色索引引用 `bg_setting_icon_1..14`。 | 项目已有 `bg_location.xml` 用 `oval` + `solid` 实现圆形背景（`app/android/app/src/main/res/drawable/bg_location.xml`），沿用同模式 | 若改为 CardView/自定义 View 实现，布局与代码结构需调整，但验收标准 AC1/AC4 需同步改写 |
| A-2 | [假设] 图标位尺寸为 32dp × 32dp 圆形背景 + 6dp padding（图标有效区 20dp），14 张 vector 的 `android:width`/`android:height` 统一为 24dp（viewport 保持各自原值），经 `<group>` 统一等比缩放 0.85（pivot 512,512），有效图案约 20.4dp，与行高 56dp 协调。 | 需求方三轮人工测试反馈：首轮"图标没缩小"→ 引入 group 缩放；次轮"0.75 太小、图标变形/大小不一"→ 根因是 14 张 vector 的 width/height 不统一（18/20/24/29dp）导致 group 缩放后视觉大小不一，故统一 width/height=24dp 并把缩放系数改为 0.85；`item_setting.xml` 行 `minHeight=56dp`，32dp 背景留 12dp 上下留白 | 若需求方期望更大/更小，仅需改 `item_setting.xml` 的 padding 或 group 的 scaleX/scaleY，不影响结构 |
| A-3 | [假设] 14 个填充色新增为 `setting_icon_bg_1..14`，日间取 `disc_playing_color_1..7` 的 7 色 + 另外 7 个协调色，夜间在 `values-night/colors.xml` 定义同名资源（可复用 `disc_playing_color_1..7` 夜间值 + 另外 7 色）。 | `colors.xml` 已有 `disc_playing_color_1..7` 高亮色与 `dialog_panel_color_1..7` 面板色，项目惯用 7 色循环；需求要求 14 色互不相同 | 若需求方对具体色值有偏好，仅需改色值，不改结构与验收逻辑 |
| A-4 | [假设] 图标与填充色的映射在 `SettingsActivity.kt` 内以 `SettingItem` 的新字段（如 `iconRes: Int`、`iconBgColor: Int`）声明，`createSettingItem()` 中 `findViewById<ImageView>(R.id.ivSettingIcon)` 绑定。 | 现有 `SettingItem` 已用数据类集中声明 title/summary/hasChevron 等展示字段，`createSettingItem()` 统一绑定（`SettingsActivity.kt` L339-L399） | 若改为独立映射表，AC3 的计数断言需调整 |
| A-5 | [假设] 图标 vector 的 `fillColor=@android:color/white` 在彩色圆形背景上对比充分，无需改图标颜色。 | 14 张图标均为白 fillColor（已核实 `ic_equalizer_setting.xml`），圆形背景为饱和色 | 若某些浅色背景上白图标对比不足，需给图标加 tint 或调整该 item 背景色 |
| A-6 | [假设] `values-night/colors.xml` 已存在且被项目使用，新增同名色资源即可实现夜间适配，无需改主题文件。 | `values-night/colors.xml` 已定义 `settings_item_bg` 等同名资源，主题 `Theme.Qing` 为 `DayNight` | 若夜间未生效，需检查主题 parent 与资源限定符 |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | 14 色中部分颜色在白底/深底上对比不足，图标辨识度差 | 中/低 | 仅调整 `colors.xml` 对应色值，不改结构；AC5 仍保证 14 色互异 |
| R-2 | 新增 32dp 图标位后行内容器 weight=1 被压缩，长标题/摘要换行异常 | 低/中 | 调整图标位尺寸或标题容器 `layout_weight`；AC6 固定尺寸断言 |
| R-6 | group 缩放系数过小导致图标细节不可辨，或 pivot 不当导致图标偏移、14 张 vector 的 width/height 不统一导致缩放后视觉大小不一 | 低/中 | 统一 14 张 vector 的 `android:width`/`android:height` 为 24dp，调整 group 的 scaleX/scaleY（当前 0.85）与 pivotX/pivotY（当前 512,512）；AC6 断言 width/height=24dp、缩放系数=0.85 且 pivot=512 |
| R-3 | `SettingItem` 新增字段后既有 14 处构造未全部补字段，导致部分 item 无图标 | 中/中 | AC3 计数断言强制 14 处均带 `iconRes`/`iconBgColor`；修复即补字段 |
| R-4 | 夜间色资源遗漏导致夜间模式下背景色缺失/默认黑 | 低/中 | AC5 断言日夜色资源名集合相同；补 `values-night/colors.xml` 即可 |
| R-5 | 改动 `item_setting.xml` 影响其他复用该布局的页面 | 低/中 | 已确认 `item_setting.xml` 仅由 `SettingsActivity.createSettingItem()` inflate（见范围核实）；回滚单文件即可 |

回滚（文件级还原，无数据库迁移、无依赖残留）：

1. 改动未提交：`git checkout -- app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt app/android/app/src/main/res/layout/item_setting.xml app/android/app/src/main/res/values/colors.xml app/android/app/src/main/res/values-night/colors.xml`，并删除新增的 `app/android/app/src/main/res/drawable/bg_setting_icon*.xml`。
2. 改动已提交：`git revert <commit>`，或 `git checkout <变更前commit> -- <上述路径>`。
3. 还原后在 `app/android` 重新 `gradle app:assembleDebug` 确认构建恢复。

## 外部参考

- 历史归档 `.harness/_archive/FEAT-20261212-0001-hello-git-commit/FEAT-20261212-0001-hello-git-commit.md`：同项目需求文档的 EARS 表、可执行验收标准（反引号命令 + 断言）、假设清单表、风险回滚表写法，本文档沿用其结构。
- 历史归档 `.harness/_archive/BUG-20261209-0001-hello-db-degraded/BUG-20261209-0001-hello-db-degraded.md`：clarify-request 块与「范围/非目标」分离写法参考。
- 未使用外部 wiki / MCP 检索：本次为常规 Android 资源与布局调整，方案成熟；`knowledge_sources.json` 仅配置 CSDN（覆盖本人已发布文章，与本主题无关），故未检索，未引入外部内容。

```json clarify-request
{
  "requestId": "CLARIFY-20261213-01",
  "status": "resolved",
  "understandingConfirmed": true,
  "questions": [
    {
      "id": "Q1",
      "priority": "P1",
      "title": "圆形背景实现方式",
      "dimension": "implementation-approach",
      "options": [
        "(a) shape oval drawable 作为 ImageView background",
        "(b) CardView 圆形裁剪",
        "(c) 自定义 View 绘制"
      ],
      "recommended": "(a) shape oval drawable",
      "answered": true,
      "answer": "需求方授权规划决策；定为 (a)，理由：项目已有 bg_location.xml 的 oval 先例，零新依赖、可随主题换色"
    },
    {
      "id": "Q2",
      "priority": "P1",
      "title": "图标尺寸",
      "dimension": "acceptance-criteria",
      "options": ["40dp 背景 + 8dp padding（24dp 图标）", "36dp 背景 + 6dp padding（24dp 图标）", "32dp 背景 + 6dp padding（24dp 图标，group 缩放 0.85）"],
      "recommended": "32dp 背景 + 6dp padding（group 缩放 0.85）",
      "answered": true,
      "answer": "需求方三轮人工测试反馈定为：圆形背景 32dp，padding 6dp，14 张 vector 的 android:width/height 统一为 24dp（viewport 不变），用 group 统一等比缩放 0.85（pivot 512,512），图标有效图案约 20.4dp，与 56dp 行高协调且图标大小一致、不变形"
    },
    {
      "id": "Q3",
      "priority": "P1",
      "title": "14 色配色来源",
      "dimension": "implementation-approach",
      "options": [
        "(a) 复用 disc_playing_color_1..7 + 新增 7 色",
        "(b) 全部新增 14 个独立色",
        "(c) 使用 M3 primary/secondary/tertiary 容器色循环"
      ],
      "recommended": "(a) 复用 disc_playing_color_1..7 + 新增 7 色",
      "answered": true,
      "answer": "需求方授权规划决策；定为 (a)，复用项目已有高亮色体系，夜间已有对应值"
    }
  ],
  "defaultAssumptions": ["A-1", "A-2", "A-3", "A-4", "A-5", "A-6"],
  "blockedUntilAnswered": []
}
```
