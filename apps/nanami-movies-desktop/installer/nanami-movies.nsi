!include "MUI2.nsh"

!ifndef APP_VERSION
  !define APP_VERSION "1.1.0"
!endif
!ifndef DIST_DIR
  !define DIST_DIR "..\build\compose\binaries\main\app\Nanami Movies"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "NanamiMovies-rotator-x64-setup.exe"
!endif

Name "Nanami Movies ${APP_VERSION}"
OutFile "${OUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\Nanami Movies"
InstallDirRegKey HKCU "Software\Maru\NanamiMovies" "InstallDir"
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
  ; Gracefully stop any older Tauri or KMP Nanami Movies process before replacing files
  nsExec::ExecToLog 'taskkill /F /IM "Nanami Movies.exe"'
  nsExec::ExecToLog 'taskkill /F /IM "nanami-movies.exe"'
  Sleep 450

  ; Wipe stale app/runtime jars from older builds so hashed classpath artifacts never collide
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"

  SetOutPath "$INSTDIR"
  File /r "${DIST_DIR}\*.*"

  WriteRegStr HKCU "Software\Maru\NanamiMovies" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "DisplayName" "Nanami Movies"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "Publisher" "Maru"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "DisplayIcon" "$INSTDIR\Nanami Movies.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies" "NoRepair" 1

  CreateDirectory "$SMPROGRAMS\Nanami Movies"
  CreateShortcut "$SMPROGRAMS\Nanami Movies\Nanami Movies.lnk" "$INSTDIR\Nanami Movies.exe" "" "$INSTDIR\Nanami Movies.exe" 0
  CreateShortcut "$DESKTOP\Nanami Movies.lnk" "$INSTDIR\Nanami Movies.exe" "" "$INSTDIR\Nanami Movies.exe" 0

  WriteUninstaller "$INSTDIR\Uninstall.exe"
SectionEnd

Section "Uninstall"
  nsExec::ExecToLog 'taskkill /F /IM "Nanami Movies.exe"'
  Sleep 350

  Delete "$DESKTOP\Nanami Movies.lnk"
  RMDir /r "$SMPROGRAMS\Nanami Movies"
  RMDir /r "$INSTDIR"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\NanamiMovies"
  DeleteRegKey HKCU "Software\Maru\NanamiMovies"
SectionEnd
