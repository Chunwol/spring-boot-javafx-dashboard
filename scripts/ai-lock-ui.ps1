#Requires -Version 5.1
param(
    [string]$StatePath = 'C:\ProgramData\PCAgent\ai-lock-state.json'
)

$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
Add-Type -TypeDefinition @'
using System.Runtime.InteropServices;
public static class PCAgentInput {
    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool BlockInput(bool block);
}
'@

$form = New-Object System.Windows.Forms.Form
$form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::None
$form.WindowState = [System.Windows.Forms.FormWindowState]::Maximized
$form.TopMost = $true
$form.ShowInTaskbar = $false
$form.BackColor = [System.Drawing.Color]::FromArgb(19, 25, 38)
$form.KeyPreview = $true
$form.Add_KeyDown({ param($sender, $eventArgs) $eventArgs.Handled = $true })
# Alt+F4 등으로 경고 화면을 닫지 못하게 한다. 해제는 서버 상태로만 한다.
$form.Add_FormClosing({ param($sender, $eventArgs) if ($script:locked) { $eventArgs.Cancel = $true } })
$form.Add_Deactivate({ if ($script:locked) { [void][PCAgentInput]::BlockInput($true); $form.TopMost = $true; $form.Activate() } })

$panel = New-Object System.Windows.Forms.Panel
$panel.Size = New-Object System.Drawing.Size(760, 390)
$panel.BackColor = [System.Drawing.Color]::FromArgb(30, 39, 57)
$panel.Anchor = [System.Windows.Forms.AnchorStyles]::None
$form.Controls.Add($panel)
$form.Add_Shown({
    $panel.Left = [Math]::Max(0, [int](($form.ClientSize.Width - $panel.Width) / 2))
    $panel.Top = [Math]::Max(0, [int](($form.ClientSize.Height - $panel.Height) / 2))
})

$title = New-Object System.Windows.Forms.Label
$title.Text = '부정행위 감지되었습니다.'
$title.ForeColor = [System.Drawing.Color]::White
$title.Font = New-Object System.Drawing.Font('Malgun Gothic', 28, [System.Drawing.FontStyle]::Bold)
$title.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
$title.SetBounds(35, 35, 690, 65)
$panel.Controls.Add($title)

$message = New-Object System.Windows.Forms.Label
$message.Text = '학과 사무실로 문의해주세요.'
$message.ForeColor = [System.Drawing.Color]::FromArgb(220, 228, 241)
$message.Font = New-Object System.Drawing.Font('Malgun Gothic', 18)
$message.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
$message.SetBounds(35, 120, 690, 45)
$panel.Controls.Add($message)

$reason = New-Object System.Windows.Forms.Label
$reason.ForeColor = [System.Drawing.Color]::FromArgb(255, 205, 110)
$reason.Font = New-Object System.Drawing.Font('Malgun Gothic', 14)
$reason.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
$reason.SetBounds(35, 190, 690, 55)
$panel.Controls.Add($reason)

$hint = New-Object System.Windows.Forms.Label
$hint.Text = '담당 교사가 관제 웹사이트에서 해제할 때까지 이 화면이 유지됩니다.'
$hint.ForeColor = [System.Drawing.Color]::FromArgb(165, 178, 198)
$hint.Font = New-Object System.Drawing.Font('Malgun Gothic', 11)
$hint.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
$hint.SetBounds(35, 300, 690, 35)
$panel.Controls.Add($hint)

$script:locked = $false
$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 1000
$timer.Add_Tick({
    $state = $null
    try {
        if (Test-Path -LiteralPath $StatePath) {
            $state = Get-Content -LiteralPath $StatePath -Raw -Encoding UTF8 | ConvertFrom-Json
        }
    } catch { }
    $isLocked = $null -ne $state -and [bool]$state.locked
    if ($isLocked) {
        if ([string]$state.title) { $title.Text = [string]$state.title }
        if ([string]$state.message) { $message.Text = [string]$state.message }
        $reason.Text = '사유: ' + [string]$state.reason
        if (-not $form.Visible) {
            $form.Show()
            $form.WindowState = [System.Windows.Forms.FormWindowState]::Maximized
            $form.Activate()
            [void][PCAgentInput]::BlockInput($true)
        }
    } elseif ($form.Visible) {
        [void][PCAgentInput]::BlockInput($false)
        $form.Hide()
    }
    $script:locked = $isLocked
})
$timer.Start()
[System.Windows.Forms.Application]::Run($form)
[void][PCAgentInput]::BlockInput($false)
