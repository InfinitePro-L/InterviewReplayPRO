@echo off
chcp 65001 >nul
set JAVA_HOME=D:\dev\jdk-17.0.21.1+2
cd /d D:\dev\nacos\nacos\bin
call startup.cmd -m standalone
pause
