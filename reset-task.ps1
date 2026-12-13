# reset-task.ps1 -- 清除当前任务状态，复位 harness 到初始态，重新开始
#
# 用法（项目根目录执行）:
#   .\reset-task.ps1              # 清 sessions 状态 + 在途需求文档
#   .\reset-task.ps1 -RevertApp   # 额外还原 app/ 下已被任务修改的已跟踪文件（git checkout -- app/）
#
# 保留: .harness/specs/、configs/、scripts/、_archive/、lessons_draft.md（教训草稿）
# 不做: 不删归档、不动 git 提交历史、不杀 opencode 进程（重启请手动）

param(
    [switch]$RevertApp
)

$ErrorActionPreference = "Stop"

# 检查是否在项目根目录
if (-not (Test-Path ".harness\sessions") -or -not (Test-Path "AGENTS.md")) {
    Write-Host "[ABORT] 请在项目根目录运行此脚本（未找到 .harness/sessions 或 AGENTS.md）" -ForegroundColor Red
    exit 1
}

# 可选：还原 app/ 下被任务修改的已跟踪文件
if ($RevertApp) {
    $changed = git status --short -- app/ 2>$null
    if ($changed) {
        git checkout -- app/
        Write-Host "[OK] app/ 已跟踪文件已还原（git checkout -- app/）"
        Write-Host "     注意: 任务新增的未跟踪文件（如新 .java）不会被还原，需手动删除"
        git status --short -- app/ | ForEach-Object { Write-Host "     残留: $_" -ForegroundColor Yellow }
    } else {
        Write-Host "[OK] app/ 无未提交改动，跳过还原"
    }
}

# 1) 清空 sessions 运行时状态（保留教训草稿）
$removed = 0
Get-ChildItem ".harness\sessions" -File -ErrorAction SilentlyContinue | ForEach-Object {
    if ($_.Name -ne "lessons_draft.md") {
        Remove-Item $_.FullName -Force
        $removed++
    }
}
Write-Host "[OK] sessions/ 清理完成（删除 $removed 个文件，lessons_draft.md 已保留）"

# 2) 删除在途需求文档（未归档的任务）
$docs = @(Get-ChildItem ".harness\deliverables\features", ".harness\deliverables\bugfixes" -File -ErrorAction SilentlyContinue)
foreach ($d in $docs) {
    Remove-Item $d.FullName -Force
    Write-Host "[OK] 已删除在途文档: $($d.Name)"
}
if (-not $docs) { Write-Host "[OK] deliverables/ 无在途文档" }

# 3) 验证复位结果
$sentinelExists = Test-Path ".harness\sessions\sentinel-state.json"
Write-Host ""
if ($sentinelExists) {
    Write-Host "[WARN] sentinel-state.json 仍存在（可能是门禁脚本重建），如需彻底复位请重新运行" -ForegroundColor Yellow
} else {
    Write-Host "[OK] 复位完成: 下次任务将从初始状态（全 pending）起步"
}
Write-Host "提示: 若 opencode 正在运行，请完全退出后重启，避免残留旧状态/旧插件代码"
