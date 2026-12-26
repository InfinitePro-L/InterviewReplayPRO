@echo off
chcp 65001 >nul
set JAVA_HOME=D:\dev\jdk-21
cd /d "C:\Users\Admin（无密码）\WorkBuddy AI\2026-10-01-15-11-19\InterviewReplay\backend"
call D:\dev\apache-maven-3.9.16\bin\mvn.cmd spring-boot:run
pause
