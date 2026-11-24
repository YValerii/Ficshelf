@echo off
rem Runs deploy.ps1 without changing PowerShell's execution policy, so it works by double-click or from cmd.
rem Usage: deploy.cmd [-Local]
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0deploy.ps1" %*
set EXITCODE=%ERRORLEVEL%
rem Keep the window open when started by double-click, so the result can be read.
rem The full path avoids other "find" tools on PATH, such as the one from Git for Windows.
echo %CMDCMDLINE% | "%SystemRoot%\System32\find.exe" /i "/c" >nul && pause
exit /b %EXITCODE%
