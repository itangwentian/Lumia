@echo off
setlocal EnableExtensions DisableDelayedExpansion

rem Drag one or more video files onto this batch file.
rem Output: a TV_Converted folder beside each source file.
rem Target: 1080p H.264 8-bit BT.709 SDR + AAC stereo in MP4.

where ffmpeg.exe >nul 2>nul
if errorlevel 1 (
    echo [ERROR] ffmpeg.exe was not found in PATH.
    echo Install FFmpeg, add its bin folder to PATH, then run this file again.
    pause
    exit /b 1
)
where ffprobe.exe >nul 2>nul
if errorlevel 1 (
    echo [ERROR] ffprobe.exe was not found in PATH.
    echo Install the complete FFmpeg package, including ffprobe.exe.
    pause
    exit /b 1
)

if "%~1"=="" (
    echo Drag video files onto this batch file to start transcoding.
    pause
    exit /b 0
)

set "FAILED=0"
:NEXT_FILE
if "%~1"=="" goto FINISH
call :CONVERT_ONE "%~1"
if errorlevel 1 set "FAILED=1"
shift
goto NEXT_FILE

:CONVERT_ONE
set "INPUT=%~1"
set "OUTDIR=%~dp1TV_Converted"
set "OUTPUT=%OUTDIR%\%~n1_TV.mp4"

if not exist "%OUTDIR%" mkdir "%OUTDIR%"
if exist "%OUTPUT%" (
    echo [SKIP] Already exists: "%OUTPUT%"
    exit /b 0
)

rem Detect HDR10, HLG, or Dolby Vision metadata. SDR sources use a direct BT.709 path.
set "HDR=0"
ffprobe.exe -v error -select_streams v:0 -show_entries stream=color_transfer,color_primaries,side_data_list -of default=nw=1:nk=1 "%INPUT%" 2>nul | findstr /I /C:"smpte2084" /C:"arib-std-b67" /C:"dolby vision" /C:"dovi" >nul && set "HDR=1"

set "FILTER=scale=1920:1080:force_original_aspect_ratio=decrease:flags=lanczos,pad=1920:1080:(ow-iw)/2:(oh-ih)/2,format=yuv420p,colorspace=all=bt709:fast=1"
if "%HDR%"=="1" (
    rem Prefer libplacebo when the installed FFmpeg provides it; it handles DV/HDR tone mapping better.
    ffmpeg.exe -hide_banner -filters 2>nul | findstr /I /C:"libplacebo" >nul
    if not errorlevel 1 (
        set "FILTER=libplacebo=colorspace=bt709:color_primaries=bt709:color_trc=bt709:tonemapping=bt.2390,scale=1920:1080:force_original_aspect_ratio=decrease:flags=lanczos,pad=1920:1080:(ow-iw)/2:(oh-ih)/2,format=yuv420p"
    ) else (
        set "FILTER=zscale=transfer=linear:npl=100,tonemap=hable:desat=0,zscale=transfer=bt709:matrix=bt709:primaries=bt709,scale=1920:1080:force_original_aspect_ratio=decrease:flags=lanczos,pad=1920:1080:(ow-iw)/2:(oh-ih)/2,format=yuv420p"
    )
    echo [SDR] HDR/Dolby Vision tone mapping enabled.
)

echo [START] "%INPUT%"
ffmpeg.exe -hide_banner -y -i "%INPUT%" ^
    -map 0:v:0 -map 0:a:0? -map_metadata 0 -sn ^
    -vf "%FILTER%" -c:v libx264 -preset medium -crf 20 -profile:v high -level:v 4.1 -pix_fmt yuv420p -tag:v avc1 ^
    -c:a aac -b:a 192k -ac 2 -movflags +faststart "%OUTPUT%"

if errorlevel 1 (
    echo [FAILED] "%INPUT%"
    if exist "%OUTPUT%" del /q "%OUTPUT%" >nul 2>nul
    exit /b 1
)
echo [DONE] "%OUTPUT%"
exit /b 0

:FINISH
if "%FAILED%"=="1" (
    echo.
    echo Some files failed. Check the messages above.
    pause
    exit /b 1
)
echo.
echo All files completed. Output folders are named TV_Converted.
pause
exit /b 0
