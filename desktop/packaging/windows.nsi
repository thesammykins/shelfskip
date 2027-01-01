Target amd64-unicode
RequestExecutionLevel user
Name "Shelfskip"
OutFile "${OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\Shelfskip"
Icon "${ICON}"
UninstallIcon "${ICON}"
ManifestDPIAware true
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Shelfskip"
VIAddVersionKey "FileDescription" "Shelfskip Setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "Shelfskip contributors"
SetCompressor /SOLID lzma
!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\Shelfskip"

Page instfiles
UninstPage uninstConfirm
UninstPage instfiles

Section
  SetOutPath "$INSTDIR"
  File "${PAYLOAD}\Shelfskip.exe"
  File "${PAYLOAD}\libmpv-2.dll"
  File "${PAYLOAD}\vulkan-1.dll"
  File "${PAYLOAD}\Notices.txt"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\Shelfskip.lnk" "$INSTDIR\Shelfskip.exe"
  WriteRegStr HKCU "${KEY}" "DisplayName" "Shelfskip"
  WriteRegStr HKCU "${KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${KEY}" "DisplayIcon" "$INSTDIR\Shelfskip.exe"
  WriteRegStr HKCU "${KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${KEY}" "NoRepair" 1
SectionEnd

Section "Uninstall"
  Delete "$SMPROGRAMS\Shelfskip.lnk"
  Delete "$INSTDIR\Shelfskip.exe"
  Delete "$INSTDIR\libmpv-2.dll"
  Delete "$INSTDIR\vulkan-1.dll"
  Delete "$INSTDIR\Notices.txt"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "${KEY}"
SectionEnd
