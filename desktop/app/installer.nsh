!macro NSIS_HOOK_PREINSTALL
  ${If} $UpdateMode = 1
  ${AndIf} ${FileExists} "$INSTDIR\${MAINBINARYNAME}.exe"
    Push $0
    Push $1
    StrCpy $1 0
    ; A program that runs can't be opened for writing. Wait for up to 30 seconds.
    ${Do}
      ClearErrors
      FileOpen $0 "$INSTDIR\${MAINBINARYNAME}.exe" a
      ${IfNot} ${Errors}
        FileClose $0
        ${ExitDo}
      ${EndIf}
      IntOp $1 $1 + 1
      Sleep 250
    ${LoopUntil} $1 >= 120
    ClearErrors
    Pop $1
    Pop $0
  ${EndIf}
!macroend

; Recording starts the app along with Windows (start_with_windows in main.rs). An update keeps that.
!macro NSIS_HOOK_POSTUNINSTALL
  ${If} $UpdateMode <> 1
    DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "WeatherTrack"
  ${EndIf}
!macroend
