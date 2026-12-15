!include "MUI2.nsh"

!ifndef APP_VERSION
  !define APP_VERSION "2.3.0"
!endif
!ifndef DIST_DIR
  !define DIST_DIR "..\build\compose\binaries\main\app\Nanami Anime"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "NanamiAnime-rotator-x64-setup.exe"
!endif

Name "Nanami Anime ${APP_VERSION}"
OutFile "${OUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\Nanami Anime"
InstallDirRegKey HKCU "Software\Maru\NanamiAnime" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
Unicode true

!define MUI_ICON "..\src\main\resources\icon.ico"
!define MUI_UNICON "..\src\main\resources\icon.ico"
!define MUI_ABORTWARNING

!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Section "Install"
  ; Gracefully stop any older Tauri or KMP Nanami Anime process before replacing files
  nsExec::ExecToLog 'taskkill /F /IM "Nanami Anime.exe"'
  nsExec::ExecToLog 'taskkill /F /IM "nanami-anime.exe"'
  Sleep 450

  ; Wipe stale app/runtime jars from older builds so hashed classpath artifacts never collide
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"

  SetOutPath "$INSTDIR"
  File /r "${DIST_DIR}\*.*"

  WriteRegStr HKCU "Software\Maru\NanamiAnime" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "DisplayName" "Nanami Anime"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "Publisher" "Maru"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "DisplayIcon" "$INSTDIR\Nanami Anime.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime" "NoRepair" 1

  CreateDirectory "$SMPROGRAMS\Nanami Anime"
  CreateShortcut "$SMPROGRAMS\Nanami Anime\Nanami Anime.lnk" "$INSTDIR\Nanami Anime.exe" "" "$INSTDIR\Nanami Anime.exe" 0
  CreateShortcut "$DESKTOP\Nanami Anime.lnk" "$INSTDIR\Nanami Anime.exe" "" "$INSTDIR\Nanami Anime.exe" 0

  WriteUninstaller "$INSTDIR\Uninstall.exe"
SectionEnd

Section "Uninstall"
  nsExec::ExecToLog 'taskkill /F /IM "Nanami Anime.exe"'
  Sleep 350

  Delete "$DESKTOP\Nanami Anime.lnk"
  RMDir /r "$SMPROGRAMS\Nanami Anime"
  RMDir /r "$INSTDIR"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiAnime"
  DeleteRegKey HKCU "Software\Maru\NanamiAnime"
SectionEnd
