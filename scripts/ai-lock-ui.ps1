#Requires -Version 5.1
param(
    [string]$StatePath = 'C:\ProgramData\PCAgent\ai-lock-state.json',
    # 지정하면 화면을 띄우거나 입력을 막지 않고 경고 화면을 그림 파일로만 저장한다.
    [string]$PreviewPath = ''
)

$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
# 일반 사용자 권한에서는 BlockInput이 실패하므로 저수준 키보드 훅으로 Alt+Tab, Win 키 등을 막는다.
Add-Type -TypeDefinition @'
using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
public static class PCAgentInput {
    private delegate IntPtr Hook(int code, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll")] private static extern IntPtr SetWindowsHookEx(int id, Hook hook, IntPtr module, uint thread);
    [DllImport("user32.dll")] private static extern bool UnhookWindowsHookEx(IntPtr hook);
    [DllImport("user32.dll")] private static extern IntPtr CallNextHookEx(IntPtr hook, int code, IntPtr wParam, IntPtr lParam);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] private static extern IntPtr GetModuleHandle(string name);
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
    private static readonly Hook Swallow = (code, wParam, lParam) => code >= 0 ? (IntPtr)1 : CallNextHookEx(IntPtr.Zero, code, wParam, lParam);
    private static IntPtr handle = IntPtr.Zero;
    public static void Block(bool block) {
        if (block && handle == IntPtr.Zero) handle = SetWindowsHookEx(13, Swallow, GetModuleHandle(null), 0);
        else if (!block && handle != IntPtr.Zero) { UnhookWindowsHookEx(handle); handle = IntPtr.Zero; }
    }
}
'@
[void][PCAgentInput]::SetProcessDPIAware()

$screen = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$virtual = [System.Windows.Forms.SystemInformation]::VirtualScreen
if ($PreviewPath) {
    $screen = New-Object System.Drawing.Rectangle(0, 0, 1920, 1080)
    $virtual = $screen
}
$scale = [Math]::Min($screen.Width / 1920.0, $screen.Height / 1080.0)
function S([int]$value) { [int][Math]::Round($value * $scale) }
function New-Color([int]$r, [int]$g, [int]$b) { [System.Drawing.Color]::FromArgb($r, $g, $b) }
function New-Text([string]$text, [int]$size, [string]$style, $color, [int]$top, [int]$height) {
    $label = New-Object System.Windows.Forms.Label
    $label.Text = $text
    $label.ForeColor = $color
    $label.Font = New-Object System.Drawing.Font('Malgun Gothic', (S $size), [System.Drawing.FontStyle]$style, [System.Drawing.GraphicsUnit]::Pixel)
    $label.TextAlign = [System.Drawing.ContentAlignment]::MiddleCenter
    $label.SetBounds((S 40), (S $top), (S 920), (S $height))
    $card.Controls.Add($label)
    $label
}

$form = New-Object System.Windows.Forms.Form
$form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::None
$form.StartPosition = [System.Windows.Forms.FormStartPosition]::Manual
$form.Bounds = $virtual
$form.TopMost = $true
$form.ShowInTaskbar = $false
$form.BackColor = New-Color 15 23 42
# Alt+F4 등으로 경고 화면을 닫지 못하게 한다. 해제는 서버 상태로만 한다.
$form.Add_FormClosing({ param($sender, $eventArgs) if ($script:locked) { $eventArgs.Cancel = $true } })

$card = New-Object System.Windows.Forms.Panel
$card.Size = New-Object System.Drawing.Size((S 1000), (S 640))
$card.BackColor = [System.Drawing.Color]::White
$card.Left = $screen.X - $virtual.X + [int](($screen.Width - $card.Width) / 2)
$card.Top = $screen.Y - $virtual.Y + [int](($screen.Height - $card.Height) / 2)
$form.Controls.Add($card)

$bar = New-Object System.Windows.Forms.Panel
$bar.BackColor = New-Color 220 53 69
$bar.SetBounds(0, 0, $card.Width, (S 14))
$card.Controls.Add($bar)

$icon = New-Object System.Windows.Forms.PictureBox
$icon.SetBounds((S 436), (S 62), (S 128), (S 128))
$icon.Add_Paint({
    param($sender, $eventArgs)
    $g = $eventArgs.Graphics
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $size = $sender.Width - 1
    $g.FillEllipse((New-Object System.Drawing.SolidBrush((New-Color 253 236 238))), 0, 0, $size, $size)
    $red = New-Object System.Drawing.SolidBrush((New-Color 220 53 69))
    $g.FillRectangle($red, [int]($size * 0.455), [int]($size * 0.24), [int]($size * 0.09), [int]($size * 0.34))
    $g.FillEllipse($red, [int]($size * 0.445), [int]($size * 0.66), [int]($size * 0.11), [int]($size * 0.11))
})
$card.Controls.Add($icon)

$title = New-Text '부정행위 감지되었습니다.' 52 'Bold' (New-Color 17 24 39) 218 80
$message = New-Text '동양미래대학교 컴퓨터공학부 사무실로 문의해주세요.' 28 'Regular' (New-Color 55 65 81) 310 90
$reason = New-Text '' 24 'Bold' (New-Color 185 28 28) 426 64
$reason.BackColor = New-Color 254 242 242
$reason.SetBounds((S 150), (S 426), (S 700), (S 64))
[void](New-Text "담당 교수 또는 조교가 해제할 때까지 이 화면이 유지됩니다." 20 'Regular' (New-Color 107 114 128) 522 36)
[void](New-Text ("동양미래대학교 컴퓨터공학부  ·  " + $env:COMPUTERNAME) 17 'Regular' (New-Color 156 163 175) 576 30)

function Set-WarningText($state) {
    if ([string]$state.title) { $title.Text = [string]$state.title }
    if ([string]$state.message) { $message.Text = [string]$state.message }
    $reason.Text = '감지 항목  ' + [string]$state.reason
}

if ($PreviewPath) {
    Set-WarningText ([pscustomobject]@{ reason = 'chatgpt.com' })
    $form.Location = New-Object System.Drawing.Point(-32000, -32000)
    $form.Show()
    [System.Windows.Forms.Application]::DoEvents()
    $bitmap = New-Object System.Drawing.Bitmap($form.Width, $form.Height)
    $form.DrawToBitmap($bitmap, (New-Object System.Drawing.Rectangle(0, 0, $form.Width, $form.Height)))
    $bitmap.Save($PreviewPath, [System.Drawing.Imaging.ImageFormat]::Png)
    $form.Close()
    return
}

$script:locked = $false
$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 500
$timer.Add_Tick({
    $state = $null
    try {
        if (Test-Path -LiteralPath $StatePath) {
            $state = Get-Content -LiteralPath $StatePath -Raw -Encoding UTF8 | ConvertFrom-Json
        }
    } catch { }
    $isLocked = $null -ne $state -and [bool]$state.locked
    $script:locked = $isLocked
    if ($isLocked) {
        Set-WarningText $state
        if (-not $form.Visible) {
            $form.Show()
            [PCAgentInput]::Block($true)
        }
        $form.TopMost = $true
        $form.Activate()
    } elseif ($form.Visible) {
        [PCAgentInput]::Block($false)
        $form.Hide()
    }
})
$timer.Start()
# Application.Run(form)은 시작하자마자 화면을 띄우므로, 잠금 상태일 때만 보이도록 컨텍스트로 돌린다.
[System.Windows.Forms.Application]::Run((New-Object System.Windows.Forms.ApplicationContext))
[PCAgentInput]::Block($false)
