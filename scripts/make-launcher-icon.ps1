# 从 frontend/public/icons/icon-512.png 生成 installer/launcher/SuperStar.ico（多尺寸，含 256 PNG 条目）。
#
#     powershell -ExecutionPolicy Bypass -File scripts\make-launcher-icon.ps1
#
# 只在换了应用图标时需要重跑；产物 SuperStar.ico 直接进仓库。
[CmdletBinding()]
param(
    [string]$Source,
    [string]$Out
)

$ErrorActionPreference = 'Stop'
$Repo = Split-Path -Parent $PSScriptRoot
if (-not $Source) { $Source = Join-Path $Repo 'frontend\public\icons\icon-512.png' }
if (-not $Out) { $Out = Join-Path $Repo 'installer\launcher\SuperStar.ico' }

Add-Type -AssemblyName System.Drawing

$sizes = @(16, 24, 32, 48, 64, 128, 256)
$sourceImage = [System.Drawing.Image]::FromFile((Resolve-Path -LiteralPath $Source).Path)

function New-ScaledBitmap {
    param([System.Drawing.Image]$Image, [int]$Size)
    $bmp = New-Object System.Drawing.Bitmap($Size, $Size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    try {
        $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
        $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
        $g.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
        $g.Clear([System.Drawing.Color]::Transparent)
        $g.DrawImage($Image, 0, 0, $Size, $Size)
    } finally {
        $g.Dispose()
    }
    return $bmp
}

function Get-PngBytes {
    param([System.Drawing.Bitmap]$Bitmap)
    $ms = New-Object System.IO.MemoryStream
    try {
        $Bitmap.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)
        return ,$ms.ToArray()
    } finally {
        $ms.Dispose()
    }
}

function Get-DibBytes {
    param([System.Drawing.Bitmap]$Bitmap, [int]$Size)
    $rect = New-Object System.Drawing.Rectangle(0, 0, $Size, $Size)
    $locked = $Bitmap.LockBits($rect, [System.Drawing.Imaging.ImageLockMode]::ReadOnly, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    try {
        $stride = [Math]::Abs($locked.Stride)
        $pixels = New-Object byte[] ($stride * $Size)
        [System.Runtime.InteropServices.Marshal]::Copy($locked.Scan0, $pixels, 0, $pixels.Length)
    } finally {
        $Bitmap.UnlockBits($locked)
    }

    $maskStride = [int]((([Math]::Ceiling($Size / 32.0)) * 4))
    $ms = New-Object System.IO.MemoryStream
    $w = New-Object System.IO.BinaryWriter($ms)
    try {
        # BITMAPINFOHEADER：高度写两倍（XOR + AND）
        $w.Write([int32]40)
        $w.Write([int32]$Size)
        $w.Write([int32]($Size * 2))
        $w.Write([int16]1)
        $w.Write([int16]32)
        $w.Write([int32]0)          # BI_RGB
        $w.Write([int32]($Size * $Size * 4))
        $w.Write([int32]0)
        $w.Write([int32]0)
        $w.Write([int32]0)
        $w.Write([int32]0)
        # XOR 位图：自下而上的 BGRA 行
        for ($y = $Size - 1; $y -ge 0; $y--) {
            $w.Write($pixels, $y * $stride, $Size * 4)
        }
        # AND 掩码：透明像素置 1，自下而上
        for ($y = $Size - 1; $y -ge 0; $y--) {
            $row = New-Object byte[] $maskStride
            for ($x = 0; $x -lt $Size; $x++) {
                $alpha = $pixels[($y * $stride) + ($x * 4) + 3]
                if ($alpha -lt 128) {
                    $byteIndex = [int][Math]::Floor($x / 8)
                    $row[$byteIndex] = $row[$byteIndex] -bor (1 -shl (7 - ($x % 8)))
                }
            }
            $w.Write($row, 0, $maskStride)
        }
        $w.Flush()
        return ,$ms.ToArray()
    } finally {
        $w.Dispose()
        $ms.Dispose()
    }
}

$images = @()
foreach ($size in $sizes) {
    $bmp = New-ScaledBitmap -Image $sourceImage -Size $size
    try {
        if ($size -ge 256) {
            $bytes = Get-PngBytes -Bitmap $bmp
        } else {
            $bytes = Get-DibBytes -Bitmap $bmp -Size $size
        }
        $images += [pscustomobject]@{ Size = $size; Bytes = $bytes }
    } finally {
        $bmp.Dispose()
    }
}
$sourceImage.Dispose()

$outDir = Split-Path -Parent $Out
if (-not (Test-Path -LiteralPath $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }

$fs = [System.IO.File]::Create($Out)
$bw = New-Object System.IO.BinaryWriter($fs)
try {
    $bw.Write([int16]0)
    $bw.Write([int16]1)
    $bw.Write([int16]$images.Count)
    $offset = 6 + (16 * $images.Count)
    foreach ($img in $images) {
        $dim = if ($img.Size -ge 256) { 0 } else { $img.Size }
        $bw.Write([byte]$dim)
        $bw.Write([byte]$dim)
        $bw.Write([byte]0)
        $bw.Write([byte]0)
        $bw.Write([int16]1)
        $bw.Write([int16]32)
        $bw.Write([int32]$img.Bytes.Length)
        $bw.Write([int32]$offset)
        $offset += $img.Bytes.Length
    }
    foreach ($img in $images) {
        $bw.Write([byte[]]$img.Bytes)
    }
    $bw.Flush()
} finally {
    $bw.Dispose()
    $fs.Dispose()
}

Write-Host ('图标已生成：' + $Out + '（' + (Get-Item -LiteralPath $Out).Length + ' 字节）')
