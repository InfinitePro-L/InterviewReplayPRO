@echo off
chcp 65001 >nul
set JAVA_HOME=D:\dev\jdk-21
set APP_NAME=interview-replay-worker
set WORKER_ENABLED=true
set NACOS_DISCOVERY_ENABLED=true
set SERVER_PORT=8081
cd /d "C:\Users\Admin（无密码）\WorkBuddy AI\2026-10-01-15-11-19\InterviewReplay\backend"
call D:\dev\apache-maven-3.9.16\bin\mvn.cmd spring-boot:run
pause
