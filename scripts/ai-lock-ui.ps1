#Requires -Version 5.1
param(
    [string]$StatePath = 'C:\ProgramData\PCAgent\ai-lock-state.json',
    # 지정하면 화면을 띄우거나 입력을 막지 않고 경고 화면을 그림 파일로만 저장한다.
    [string]$PreviewPath = ''
)

$ErrorActionPreference = 'SilentlyContinue'
# 같은 폴더에 교수PC 감독창의 화면 잠금·공지 상태와 문의센터 화면 캡처 요청이 온다.
$agentDir = Split-Path -Parent $StatePath
$ClassroomPath = Join-Path $agentDir 'classroom-state.json'
$CaptureDir = Join-Path $agentDir 'capture'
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

$script:accent = New-Color 220 53 69
$script:accentSoft = New-Color 253 236 238
$bar = New-Object System.Windows.Forms.Panel
$bar.BackColor = $script:accent
$bar.SetBounds(0, 0, $card.Width, (S 14))
$card.Controls.Add($bar)

$icon = New-Object System.Windows.Forms.PictureBox
$icon.SetBounds((S 436), (S 62), (S 128), (S 128))
$icon.Add_Paint({
    param($sender, $eventArgs)
    $g = $eventArgs.Graphics
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $size = $sender.Width - 1
    $g.FillEllipse((New-Object System.Drawing.SolidBrush($script:accentSoft)), 0, 0, $size, $size)
    $red = New-Object System.Drawing.SolidBrush($script:accent)
    $g.FillRectangle($red, [int]($size * 0.455), [int]($size * 0.24), [int]($size * 0.09), [int]($size * 0.34))
    $g.FillEllipse($red, [int]($size * 0.445), [int]($size * 0.66), [int]($size * 0.11), [int]($size * 0.11))
})
$card.Controls.Add($icon)

$title = New-Text '부정행위 감지되었습니다.' 52 'Bold' (New-Color 17 24 39) 218 80
$message = New-Text '동양미래대학교 컴퓨터공학부 사무실로 문의해주세요.' 28 'Regular' (New-Color 55 65 81) 310 90
$reason = New-Text '' 24 'Bold' (New-Color 185 28 28) 426 64
$reason.BackColor = New-Color 254 242 242
$reason.SetBounds((S 150), (S 426), (S 700), (S 64))
$footer = New-Text "담당 교수 또는 조교가 해제할 때까지 이 화면이 유지됩니다." 20 'Regular' (New-Color 107 114 128) 522 36
[void](New-Text ("동양미래대학교 컴퓨터공학부  ·  " + $env:COMPUTERNAME) 17 'Regular' (New-Color 156 163 175) 576 30)

$defaultTitle = $title.Text
$defaultMessage = $message.Text
$defaultFooter = $footer.Text

function Set-Accent($color, $soft) {
    $script:accent = $color
    $script:accentSoft = $soft
    $bar.BackColor = $color
    $icon.Invalidate()
}

function Set-WarningText($state) {
    Set-Accent (New-Color 220 53 69) (New-Color 253 236 238)
    $title.Text = if ([string]$state.title) { [string]$state.title } else { $defaultTitle }
    $message.Text = if ([string]$state.message) { [string]$state.message } else { $defaultMessage }
    $reason.Text = '감지 항목  ' + [string]$state.reason
    $reason.Visible = $true
    $footer.Text = $defaultFooter
}

# 교수PC 감독창에서 건 잠금. 부정행위 경고와 구분되게 파란색으로 보인다.
function Set-ClassroomLockText($state) {
    Set-Accent (New-Color 37 99 235) (New-Color 219 234 254)
    $title.Text = '화면이 잠겼습니다'
    $message.Text = if ([string]$state.lockMessage) { [string]$state.lockMessage } else { '교수님 안내가 있을 때까지 잠시 기다려 주세요.' }
    $reason.Visible = $false
    $footer.Text = '교수님이 잠금을 풀면 이 화면은 바로 사라집니다.'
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

# 공지는 입력을 막지 않는 작은 창으로 한 번만 띄운다.
$notice = New-Object System.Windows.Forms.Form
$notice.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedDialog
$notice.ControlBox = $false
$notice.StartPosition = [System.Windows.Forms.FormStartPosition]::Manual
$notice.TopMost = $true
$notice.ShowInTaskbar = $false
$notice.BackColor = [System.Drawing.Color]::White
$notice.Text = '공지'
$notice.ClientSize = New-Object System.Drawing.Size((S 720), (S 400))
$notice.Left = $screen.X + [int](($screen.Width - $notice.Width) / 2)
$notice.Top = $screen.Y + [int](($screen.Height - $notice.Height) / 2)
$noticeBar = New-Object System.Windows.Forms.Panel
$noticeBar.BackColor = New-Color 37 99 235
$noticeBar.SetBounds(0, 0, (S 720), (S 10))
$notice.Controls.Add($noticeBar)
$noticeTitle = New-Object System.Windows.Forms.Label
$noticeTitle.Text = '교수님 공지'
$noticeTitle.ForeColor = New-Color 17 24 39
$noticeTitle.Font = New-Object System.Drawing.Font('Malgun Gothic', (S 30), [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
$noticeTitle.SetBounds((S 40), (S 36), (S 640), (S 50))
$notice.Controls.Add($noticeTitle)
$noticeText = New-Object System.Windows.Forms.Label
$noticeText.ForeColor = New-Color 55 65 81
$noticeText.Font = New-Object System.Drawing.Font('Malgun Gothic', (S 22), [System.Drawing.FontStyle]::Regular, [System.Drawing.GraphicsUnit]::Pixel)
$noticeText.SetBounds((S 40), (S 100), (S 640), (S 200))
$notice.Controls.Add($noticeText)
$noticeOk = New-Object System.Windows.Forms.Button
$noticeOk.Text = '확인'
$noticeOk.Font = New-Object System.Drawing.Font('Malgun Gothic', (S 20), [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
$noticeOk.BackColor = New-Color 37 99 235
$noticeOk.ForeColor = [System.Drawing.Color]::White
$noticeOk.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
$noticeOk.SetBounds((S 520), (S 316), (S 160), (S 56))
$noticeOk.Add_Click({ $notice.Hide() })
$notice.Controls.Add($noticeOk)
$notice.AcceptButton = $noticeOk
$script:shownNotice = 0

function Read-Json([string]$path) {
    try {
        if (Test-Path -LiteralPath $path) {
            return Get-Content -LiteralPath $path -Raw -Encoding UTF8 | ConvertFrom-Json
        }
    } catch { }
    return $null
}

# 문의센터 아이콘을 누르면 에이전트가 요청 파일을 남긴다. 그때의 주 모니터 화면을 JPEG로 저장한다.
$script:lastCapture = ''
function Save-Screen([string]$target) {
    $bounds = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bitmap = New-Object System.Drawing.Bitmap($bounds.Width, $bounds.Height)
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    try {
        $graphics.CopyFromScreen($bounds.Location, [System.Drawing.Point]::Empty, $bounds.Size)
        $width = [Math]::Min($bounds.Width, 1600)
        $height = [int][Math]::Round($bounds.Height * $width / $bounds.Width)
        $scaled = New-Object System.Drawing.Bitmap($bitmap, $width, $height)
        try {
            $codec = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' } | Select-Object -First 1
            $parameters = New-Object System.Drawing.Imaging.EncoderParameters(1)
            $parameters.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, [long]60)
            $temporary = $target + '.tmp'
            $scaled.Save($temporary, $codec, $parameters)
            Move-Item -LiteralPath $temporary -Destination $target -Force
        } finally {
            $scaled.Dispose()
        }
    } finally {
        $graphics.Dispose()
        $bitmap.Dispose()
    }
}

function Invoke-CaptureRequest {
    $requestPath = Join-Path $CaptureDir 'request.txt'
    if (-not (Test-Path -LiteralPath $requestPath)) { return }
    $id = ([string](Get-Content -LiteralPath $requestPath -Raw)).Trim()
    if ($id -notmatch '^[A-Za-z0-9-]{8,64}$' -or $id -eq $script:lastCapture) { return }
    $script:lastCapture = $id
    # 잠금 화면이 떠 있으면 학생 화면이 아니므로 찍지 않는다.
    if ($form.Visible) { return }
    try { Save-Screen (Join-Path $CaptureDir ($id + '.jpg')) } catch { }
}

$script:locked = $false
$timer = New-Object System.Windows.Forms.Timer
$timer.Interval = 500
$timer.Add_Tick({
    $state = Read-Json $StatePath
    $classroom = Read-Json $ClassroomPath
    $aiLocked = $null -ne $state -and [bool]$state.locked
    $classroomLocked = $null -ne $classroom -and [bool]$classroom.locked
    $isLocked = $aiLocked -or $classroomLocked
    $script:locked = $isLocked

    if ($null -ne $classroom) {
        $noticeId = [long]$classroom.noticeId
        if ($noticeId -gt 0 -and $noticeId -ne $script:shownNotice -and [string]$classroom.noticeText) {
            $script:shownNotice = $noticeId
            $noticeText.Text = [string]$classroom.noticeText
            $notice.Show()
            $notice.Activate()
        } elseif ($noticeId -eq 0 -and $notice.Visible) {
            $notice.Hide()
        }
    }

    if ($isLocked) {
        if ($aiLocked) { Set-WarningText $state } else { Set-ClassroomLockText $classroom }
        if (-not $form.Visible) {
            $form.Show()
            [PCAgentInput]::Block($true)
        }
        $form.TopMost = $true
        if ($notice.Visible) { $notice.TopMost = $true; $notice.Activate() } else { $form.Activate() }
    } elseif ($form.Visible) {
        [PCAgentInput]::Block($false)
        $form.Hide()
    }

    Invoke-CaptureRequest
})
$timer.Start()
# Application.Run(form)은 시작하자마자 화면을 띄우므로, 잠금 상태일 때만 보이도록 컨텍스트로 돌린다.
[System.Windows.Forms.Application]::Run((New-Object System.Windows.Forms.ApplicationContext))
[PCAgentInput]::Block($false)
