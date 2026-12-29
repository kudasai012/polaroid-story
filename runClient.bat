@echo off
setlocal
cd /d "%~dp0"
call gradlew.bat runClient --args="--username Player2"
echo.
pause
endlocal
