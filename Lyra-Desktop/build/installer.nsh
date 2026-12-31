; 更新/安装前强制检查并关闭旧版 Lyra：不自动结束进程，要求用户先完全退出（含托盘）
!macro customCheckAppRunning
  ${If} ${Silent}
    ; 静默安装（例如应用内更新器拉起）：等待旧进程自行退出，最多 30 秒；超时直接取消，避免文件被占用
    StrCpy $R1 0
    silent_wait_loop:
      !insertmacro FIND_PROCESS "${APP_EXECUTABLE_FILENAME}" $R0
      ${If} $R0 != 0
        Goto silent_wait_done
      ${EndIf}
      IntOp $R1 $R1 + 1
      ${If} $R1 >= 60
        Quit
      ${EndIf}
      Sleep 500
      Goto silent_wait_loop
    silent_wait_done:
  ${Else}
    app_running_loop:
      !insertmacro FIND_PROCESS "${APP_EXECUTABLE_FILENAME}" $R0
      ${If} $R0 == 0
        MessageBox MB_OKCANCEL|MB_ICONEXCLAMATION "检测到 Lyra 正在运行。$\r$\n$\r$\n安装或更新前请先完全关闭 Lyra：$\r$\n右键任务栏右下角的 Lyra 托盘图标，选择「退出」。$\r$\n$\r$\n关闭后点击「确定」继续；点击「取消」退出安装程序。" /SD IDCANCEL IDOK app_running_loop
        Quit
      ${EndIf}
  ${EndIf}
!macroend
