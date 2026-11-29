@echo off
chcp 65001 >nul
title Cai Dat Binh Oi R1 V2 Full
cd /d "%~dp0"

set "ADB=%~dp0adb.exe"
set "APK=%~dp0BinhOi-R1-v2.0.apk"

if exist "%ADB%" goto CHK_APK
echo [LOI] Copy file nay va BinhOi-R1-v2.0.apk vao thu muc platform-tools noi co adb.exe!
pause
exit /b 1

:CHK_APK
if exist "%APK%" goto RUN_INSTALL
echo [LOI] Khong tim thay BinhOi-R1-v2.0.apk trong thu muc nay!
pause
exit /b 1

:RUN_INSTALL
set "R1_IP="
set /p "R1_IP=Nhap IP loa Phicomm R1 [192.168.1.111]: "
if "%R1_IP%"=="" set "R1_IP=192.168.1.111"

echo [1/4] Reset ADB va ket noi toi %R1_IP%:5555 ...
"%ADB%" kill-server >nul 2>&1
"%ADB%" connect "%R1_IP%:5555"

echo [2/4] Day file BinhOi-R1-v2.0.apk len loa...
"%ADB%" -s "%R1_IP%:5555" push "%APK%" /data/local/tmp/BinhOi-R1-v2.0.apk

echo [3/4] Go ban cu va cai ban V2...
"%ADB%" -s "%R1_IP%:5555" shell am force-stop info.dourok.voicebot >nul 2>&1
"%ADB%" -s "%R1_IP%:5555" shell /system/bin/pm uninstall com.binhoi.r1 >nul 2>&1
"%ADB%" -s "%R1_IP%:5555" shell /system/bin/pm install /data/local/tmp/BinhOi-R1-v2.0.apk

echo [4/4] Khoi chay Binh Oi V2...
"%ADB%" -s "%R1_IP%:5555" shell am start -n com.binhoi.r1/vn.binhoi.r1.MainActivity

echo.
echo HOAN TAT! Dang mo trang http://%R1_IP%:8088 ...
start "" "http://%R1_IP%:8088"
pause
