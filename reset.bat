@echo off
call "%~dp0run.bat" --reset %*
exit /b %errorlevel%
