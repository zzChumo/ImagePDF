@echo off
setlocal EnableExtensions
cd /d "%~dp0"

set "OUT="
for %%F in ("*.exe.part01") do if not defined OUT set "OUT=%%~nF"

if not defined OUT (
  echo [ERROR] Missing part01 file.
  echo Download all 5 part files and this script into the same folder, then run again.
  if /i not "%~1"=="--no-pause" pause
  exit /b 1
)

set "MISSING="
for %%N in (01 02 03 04 05) do if not exist "%OUT%.part%%N" set "MISSING=1"
if defined MISSING (
  echo [ERROR] Missing one or more part files: part01 to part05.
  echo Download all 5 part files and this script into the same folder, then run again.
  if /i not "%~1"=="--no-pause" pause
  exit /b 1
)

echo Merging 5 parts into "%OUT%" ...
copy /b "%OUT%.part01"+"%OUT%.part02"+"%OUT%.part03"+"%OUT%.part04"+"%OUT%.part05" "%OUT%" >nul
if errorlevel 1 (
  echo [ERROR] Merge failed. Check free disk space and folder write permission.
  if /i not "%~1"=="--no-pause" pause
  exit /b 1
)

set "EXPECTED=816D2EE8C69F2900DE5F6EB572B4643FC9AEE85980C242A70446A23C1263E6EE"
set "HASH="
for /f "skip=1 tokens=*" %%H in ('certutil -hashfile "%OUT%" SHA256 ^| findstr /r "^[0-9a-fA-F ]*$"') do if not defined HASH set "HASH=%%H"
set "HASH=%HASH: =%"

if /i not "%HASH%"=="%EXPECTED%" (
  echo [ERROR] SHA256 verification failed. The download may be incomplete.
  echo Expected: %EXPECTED%
  echo Actual:   %HASH%
  echo Please download all parts again and retry.
  if /i not "%~1"=="--no-pause" pause
  exit /b 1
)

echo.
echo [OK] Created "%OUT%". SHA256 verified.
echo Move the exe into the folder that contains your PDFs, then double-click it.
if /i not "%~1"=="--no-pause" pause
exit /b 0
