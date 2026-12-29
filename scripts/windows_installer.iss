; The AppId and previous install scope/path must remain stable across upgrades.
; Required ISCC defines: AppVersion, ReleaseDir, IconFile, PackageDir.
[Setup]
AppId={{8E9A5D2B-4F31-4C19-9A62-7B8D1E3F4A50}
AppName=星汇影视
AppVersion={#AppVersion}
AppPublisher=Pilipala
DefaultDirName={autopf}\Marco Movie
DefaultGroupName=星汇影视
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
UsePreviousAppDir=yes
UsePreviousPrivileges=yes
UsePreviousTasks=yes
OutputDir={#PackageDir}
OutputBaseFilename=MarcoMovie-{#AppVersion}-windows-setup
SetupIconFile={#IconFile}
UninstallDisplayIcon={app}\MarcoMovie-{#AppVersion}.ico
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ShowLanguageDialog=no
CloseApplications=force
CloseApplicationsFilter=*.exe,*.dll
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible

[Languages]
Name: "chinesesimplified"; MessagesFile: "compiler:Default.isl,{#ChineseMessagesFile}"

[InstallDelete]
Type: filesandordirs; Name: "{app}\data\flutter_assets"
Type: filesandordirs; Name: "{app}\data\python"
Type: files; Name: "{app}\data\app.so"
Type: files; Name: "{app}\*.dll"
Type: files; Name: "{app}\marco_movie.exe"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式(&D)"; GroupDescription: "附加快捷方式："

[Files]
Source: "{#ReleaseDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\星汇影视"; Filename: "{app}\marco_movie.exe"; WorkingDir: "{app}"; IconFilename: "{app}\MarcoMovie-{#AppVersion}.ico"
Name: "{autodesktop}\星汇影视"; Filename: "{app}\marco_movie.exe"; WorkingDir: "{app}"; IconFilename: "{app}\MarcoMovie-{#AppVersion}.ico"; Tasks: desktopicon
; Retain and refresh an existing shortcut even when an old install did not save task selection.
Name: "{autodesktop}\星汇影视"; Filename: "{app}\marco_movie.exe"; WorkingDir: "{app}"; IconFilename: "{app}\MarcoMovie-{#AppVersion}.ico"; Check: RefreshExistingDesktopShortcut

[Run]
Filename: "{app}\marco_movie.exe"; Description: "立即启动星汇影视"; WorkingDir: "{app}"; Flags: nowait postinstall

[Code]
// Only migrate legacy shortcuts that point at this installation.
function IsAppShortcut(Path: String): Boolean;
var
  Shell, Shortcut: Variant;
  Target: String;
begin
  Result := False;
  if not FileExists(Path) then exit;
  try
    Shell := CreateOleObject('WScript.Shell');
    Shortcut := Shell.CreateShortcut(Path);
    Target := Shortcut.TargetPath;
    Result := CompareText(Target, ExpandConstant('{app}\marco_movie.exe')) = 0;
  except
    Log('Could not inspect legacy shortcut: ' + Path);
  end;
end;

function RefreshExistingDesktopShortcut: Boolean;
begin
  Result := (not WizardIsTaskSelected('desktopicon')) and
    (IsAppShortcut(ExpandConstant('{autodesktop}\星汇影视.lnk')) or
     IsAppShortcut(ExpandConstant('{autodesktop}\玩界影视.lnk')) or
     IsAppShortcut(ExpandConstant('{autodesktop}\Marco Movie.lnk')));
end;

// Inno Setup 6 uses a 32-bit setup process, including for x64 applications.
// Both pointer arguments are null; Integer keeps this compatible with its Pascal runtime.
procedure SHChangeNotify(wEventId: Integer; uFlags: Cardinal; dwItem1, dwItem2: Integer);
  external 'SHChangeNotify@shell32.dll stdcall';

// 仅在新快捷方式已就位后清理同一安装的旧名，保留用户自建的同名快捷方式
procedure MigrateAppShortcut(Folder, OldName: String);
var
  OldPath: String;
begin
  OldPath := ExpandConstant(Folder + '\' + OldName + '.lnk');
  if IsAppShortcut(ExpandConstant(Folder + '\星汇影视.lnk')) and IsAppShortcut(OldPath) then
    DeleteFile(OldPath);
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    MigrateAppShortcut('{autodesktop}', '玩界影视');
    MigrateAppShortcut('{autodesktop}', 'Marco Movie');
    MigrateAppShortcut('{group}', '玩界影视');
    MigrateAppShortcut('{group}', 'Marco Movie');
    SHChangeNotify($08000000, 0, 0, 0);
  end;
end;
