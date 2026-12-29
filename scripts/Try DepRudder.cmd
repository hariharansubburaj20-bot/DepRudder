@echo off
setlocal
title DepRudder - Trading demo
pushd "%~dp0examples\trading" || exit /b 1
set "PATH=%~dp0;%PATH%"
"%~dp0DepRudder.exe" init
"%~dp0DepRudder.exe" plan trade-service
echo.
echo You are in the trading example. This preview has not started any containers.
echo.
echo   deprudder doctor
echo   deprudder up trade-service
echo   deprudder status
echo   deprudder logs trade-service --tail 10
echo   deprudder down trade-service
echo.
echo Type exit to close this window.
"%ComSpec%" /D /K
popd
endlocal
