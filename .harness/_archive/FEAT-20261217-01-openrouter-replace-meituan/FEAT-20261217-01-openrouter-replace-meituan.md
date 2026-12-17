# AI 提供商列表：删除 Meituan，新增 OpenRouter

taskId：`FEAT-20261217-01-openrouter-replace-meituan`

## 背景与目标

当前 AI 提供商列表包含 13 个提供商，其中 Meituan 需要移除，替换为 OpenRouter。

目标：
1. 删除 `PROVIDER_MEITUAN` 常量及其 provider 配置
2. 新增 `PROVIDER_OPENROUTER` 常量及其 provider 配置
3. 保持提供商总数为 13 个（OpenRouter 替换 Meituan 的位置）
4. 使用现有的 `ic_ai_logo_openrouter.xml` 图标资源
5. 人工测试反馈修复：AI 集成页「选择模型」与「AI 提供商」的值文本需限制最大展示长度，超长截断，且行布局必须保证标题与右侧箭头始终可见

## 范围

允许触碰的路径：
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt` — 修改提供商配置表
- `app/android/app/src/main/res/drawable/ic_ai_logo_meituan.xml` — 删除 Meituan 图标资源（用户要求「含资源文件」）
- `app/android/app/src/main/res/drawable/ic_ai_logo_openrouter.xml` — 现有 OpenRouter 图标资源（内容不改动，随本次提交纳入版本库）
- `app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` — 限制提供商名/模型名展示最大长度
- `app/android/app/src/main/res/layout/item_ai_setting_row.xml` — 约束值文本布局，保证标题与右侧箭头可见
- `app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` — 人工测试反馈修复：手动新增模型后列表置顶与 Room Flow 异步刷新的时序问题（pendingScrollToTop 标志位，滚动在数据提交后执行）

## 假设清单

- 图标资源 `ic_ai_logo_openrouter.xml` 已存在于工作区 `app/android/app/src/main/res/drawable/`（当前未被 git 跟踪，随本次提交入库）
- OpenRouter API 兼容 OpenAI 格式（chat/completions + Bearer token）
- 无需修改其他业务代码（API KEY 存储、模型选择、连通性测试等复用现有逻辑）

## 风险与回滚方案

- **风险**：providerId 变更可能导致已保存的 API KEY 无法匹配（但 Meituan 为新增提供商，用户数据极少）
- **回滚**：`git revert` 提交即可恢复 Meituan 配置

## 验收标准

- [ ] AC1：断言 `AiProviderRegistry.kt` 不含 `PROVIDER_MEITUAN` 常量。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert 'PROVIDER_MEITUAN' not in s"`
- [ ] AC2：断言 `AiProviderRegistry.kt` 的 `providers` 列表不含 meituan 的 provider 配置。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert 'meituan' not in s.lower()"`
- [ ] AC3：断言 `AiProviderRegistry.kt` 含 `PROVIDER_OPENROUTER = "openrouter"` 常量。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert 'PROVIDER_OPENROUTER' in s and 'openrouter' in s"`
- [ ] AC4：断言 OpenRouter provider 配置正确。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert 'PROVIDER_OPENROUTER = \"openrouter\"' in s; assert 'displayName = \"OpenRouter\"' in s; assert 'baseUrl = \"https://openrouter.ai/api/v1\"' in s; assert 'modelPath = \"/models/user\"' in s; assert 'openaiCompatible = true' in s; assert 'chatPath = OPENAI_CHAT_PATH' in s; assert 'OPENAI_CHAT_PATH = \"/chat/completions\"' in s; assert 'logoRes = R.drawable.ic_ai_logo_openrouter' in s"`
- [ ] AC5：断言提供商列表总数为 13 个。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); n=s.count('providerId = PROVIDER_'); assert n == 13, f'提供商数量: {n}'"`
- [ ] AC6：断言 `defaultProvider()` 返回 OpenAI。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert 'defaultProvider' in s"`
- [ ] AC7：编译通过。验证：`gradle app:compileDebugKotlin` 退出码 0
- [ ] AC8：断言 Meituan 图标资源文件已删除。验证：`python -c "import pathlib; assert not pathlib.Path('app/android/app/src/main/res/drawable/ic_ai_logo_meituan.xml').exists(), 'ic_ai_logo_meituan.xml 仍存在'"`
- [ ] AC9：断言 OpenRouter 图标资源存在且为 vector drawable。验证：`python -c "import pathlib; p=pathlib.Path('app/android/app/src/main/res/drawable/ic_ai_logo_openrouter.xml'); assert p.is_file() and '<vector' in p.read_text(encoding='utf-8'), 'ic_ai_logo_openrouter.xml 缺失或非 vector'"`
- [ ] AC10（值文本展示不做字符截断，依赖布局自动省略）：断言 `AiIntegrationActivity.kt` **不含** `MAX_DISPLAY_NAME_LENGTH` 与 `limitDisplayName`（16 字符手动截断过激，改为依赖 `item_ai_setting_row.xml` 的 `ellipsize` 自动省略），提供商与模型两处 `tvValue` 直接赋值原始名称（`itemProvider.tvValue.text = provider.displayName` 等）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'MAX_DISPLAY_NAME_LENGTH' not in s and 'limitDisplayName' not in s; assert 'itemProvider.tvValue.text = provider.displayName' in s"``
- [ ] AC11：断言设置行布局约束模型/提供商值文本：`tvLabel` 宽度 `wrap_content`，`tvValue` 宽度 `0dp`、weight 1、单行省略、右对齐，从而标题与箭头不被挤出。验证：`python -c "import xml.etree.ElementTree as ET; ns='{http://schemas.android.com/apk/res/android}'; r=ET.parse('app/android/app/src/main/res/layout/item_ai_setting_row.xml').getroot(); tv=[e for e in r if e.get(ns+'id')=='@+id/tvValue'][0]; lb=[e for e in r if e.get(ns+'id')=='@+id/tvLabel'][0]; assert lb.get(ns+'layout_width')=='wrap_content'; assert tv.get(ns+'layout_width')=='0dp' and tv.get(ns+'layout_weight')=='1' and tv.get(ns+'maxLines')=='1' and tv.get(ns+'ellipsize')=='end' and tv.get(ns+'gravity')=='end|center_vertical'"`

## 非功能需求

- 仅修改配置文件，无业务逻辑变更
- 图标资源已存在，无需新建内容（随本次提交纳入版本库）
- 提供商总数保持 13 个
- AI 集成页模型名称与提供商名称展示：不做字符数截断，由 `item_ai_setting_row.xml` 布局自动省略（`tvValue` weight=1 + `ellipsize=end`，超长时在可用宽度内截断）；label 与箭头在任何名称长度下保持可见（`tvLabel` wrap_content、箭头固定 24dp），并保留间距（value 与 label 间 marginStart 8dp、与箭头间 marginEnd 4dp + 箭头 marginStart 8dp）

## clarify-request

```json clarify-request
{
  "understandingConfirmed": true,
  "questions": [],
  "notes": "需求明确：删除 Meituan、新增 OpenRouter、配置参数已提供、图标已存在，无未决问题。"
}
```