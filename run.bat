@echo off
setlocal
cd /d "%~dp0"
set "IPC=..\PipeIPC"
if not exist "%IPC%\pipeipc.jar" set "IPC=..\PipeIPC-tmp"
if not exist "%IPC%\pipeipc.jar" (echo pipeipc.jar not found. Run build.bat in the sibling PipeIPC folder first.& exit /b 1)
javac -encoding UTF-8 -d "%TEMP%\robot-gui" -cp "%IPC%\pipeipc.jar" GUI.java RobotLink.java Keymap.java || exit /b 1
java "-Djava.library.path=%IPC%" -cp "%TEMP%\robot-gui;%IPC%\pipeipc.jar" GUI
