; Instalador de DB-Shield para MySQL en Windows (Inno Setup 6).
; Compilar:  ISCC.exe dbshield-mysql.iss   (necesita dbshield.dll en ..\..\dist-windows\)
; El trabajo lo hace install-dbshield.ps1; este asistente solo pide los datos y lo ejecuta.
;
; Instalación desatendida (los valores que falten toman el valor por defecto):
;   DBShield-MySQL-Setup-x.y.z.exe /VERYSILENT /SUPPRESSMSGBOXES /KEY=dba_... /MODE=block
;     /SERVICES=MySQL84,MySQL80 /ADMINUSER=root /ADMINPASSWORD=... /EXEMPT=root /URL=https://db-shield.lat
; Desinstalación desatendida:
;   unins000.exe /VERYSILENT /SUPPRESSMSGBOXES /ADMINPASSWORD=...
; (/ADMINPASSWORD en la línea de comandos queda visible para otros procesos del equipo mientras
;  dura la instalación; sin él, en modo desatendido se usa la contraseña vacía.)

#define AppVersion "2.0.0"

; FIRMA: sin firma de código, Windows Smart App Control bloquea Setup.exe y el desinstalador
; (código 1, sin log; eventos 3077/3118 en CodeIntegrity) y SmartScreen avisa al usuario.
; Con un certificado de firma de código (OV/EV o Azure Trusted Signing):
;   ISCC.exe /DFirmar "/Sfirma=signtool.exe sign /fd sha256 /tr http://timestamp.digicert.com /td sha256 /a $f" dbshield-mysql.iss
; El plugin dbshield.dll conviene firmarlo también con signtool antes de compilar.

[Setup]
AppId={{6F1C2A7E-3B5D-4C8F-9A21-DB5A1E1D2B10}
AppName=DB-Shield para MySQL
AppVersion={#AppVersion}
AppPublisher=DB-Shield
AppPublisherURL=https://db-shield.lat
DefaultDirName={autopf}\DB-Shield\MySQL
DisableDirPage=yes
DisableProgramGroupPage=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=..\..\dist-windows
OutputBaseFilename=DBShield-MySQL-Setup-{#AppVersion}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
UninstallDisplayName=DB-Shield para MySQL
SetupLogging=yes
#ifdef Firmar
SignTool=firma
SignedUninstaller=yes
#endif

[Languages]
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"

[Files]
Source: "..\..\dist-windows\dbshield.dll"; DestDir: "{app}"; Flags: ignoreversion
Source: "install-dbshield.ps1"; DestDir: "{app}"; Flags: ignoreversion

[UninstallRun]
; Quita el plugin de las instancias donde se instaló. La consola pide la contraseña de MySQL.
Filename: "{sys}\WindowsPowerShell\v1.0\powershell.exe"; \
  Parameters: "-NoProfile -ExecutionPolicy Bypass -File ""{app}\install-dbshield.ps1"" -Action Uninstall -Service ""{code:GetSavedServices}"" -AdminUser ""{code:GetSavedAdminUser}"" -LogFile ""{app}\desinstalacion.log"" {code:GetUninstallFlags}"; \
  Flags: waituntilterminated; RunOnceId: "QuitarPlugin"

[Code]
var
  InstancesPage: TInputOptionWizardPage;
  PanelPage: TInputQueryWizardPage;
  ModePage: TInputOptionWizardPage;
  AuthPage: TInputQueryWizardPage;
  ServiceNames: TStringList;
  ScriptPath, PowerShell: String;

function SetEnvironmentVariable(Name, Value: String): Boolean;
  external 'SetEnvironmentVariableW@kernel32.dll stdcall';

{ Valor de /NOMBRE=valor en la línea de comandos; Found indica si se dio (aunque sea vacío). }
function CmdParam(const Name: String; var Found: Boolean): String;
var I: Integer; Prefix: String;
begin
  Result := ''; Found := False;
  Prefix := '/' + Uppercase(Name) + '=';
  for I := 1 to ParamCount do
    if Uppercase(Copy(ParamStr(I), 1, Length(Prefix))) = Prefix then begin
      Result := Copy(ParamStr(I), Length(Prefix) + 1, Length(ParamStr(I)));
      Found := True;
    end;
end;

function ParamOr(const Name, Default: String): String;
var Found: Boolean;
begin
  Result := CmdParam(Name, Found);
  if not Found then Result := Default;
end;

function SplitField(var S: String): String;
var P: Integer;
begin
  P := Pos('|', S);
  if P = 0 then begin Result := S; S := ''; end
  else begin Result := Copy(S, 1, P - 1); S := Copy(S, P + 1, Length(S)); end;
end;

function JsonText(const S: String): String;
var I: Integer; C: String;
begin
  Result := '';
  for I := 1 to Length(S) do begin
    C := Copy(S, I, 1);
    if C = '\' then C := '\\'
    else if C = '"' then C := '\"'
    else if Ord(S[I]) < 32 then C := ' ';
    Result := Result + C;
  end;
  Result := '"' + Result + '"';
end;

procedure LoadInstances(var Unsupported: String);
var Lines: TArrayOfString; I, Code: Integer; Line, Name, Version, Port, Ok, Reason, ListFile, Wanted: String;
begin
  Wanted := ',' + Uppercase(ParamOr('SERVICES', '')) + ',';
  ListFile := ExpandConstant('{tmp}\instancias.txt');
  Exec(PowerShell, '-NoProfile -ExecutionPolicy Bypass -File "' + ScriptPath + '" -Action List -ListFile "' + ListFile + '"',
       '', SW_HIDE, ewWaitUntilTerminated, Code);
  Unsupported := '';
  if LoadStringsFromFile(ListFile, Lines) then
    for I := 0 to GetArrayLength(Lines) - 1 do begin
      Line := Trim(Lines[I]);
      if Line = '' then Continue;
      Name := SplitField(Line); Version := SplitField(Line); Port := SplitField(Line);
      Ok := SplitField(Line); Reason := Line;
      if Ok = '1' then begin
        InstancesPage.Add(Name + '  (MySQL ' + Version + ', puerto ' + Port + ')');
        { Por defecto todas; con /SERVICES=, solo las indicadas. }
        InstancesPage.Values[ServiceNames.Count] := (Wanted = ',,') or (Pos(',' + Uppercase(Name) + ',', Wanted) > 0);
        ServiceNames.Add(Name);
      end else
        Unsupported := Unsupported + #13#10 + '• ' + Name + ': ' + Reason;
    end;
end;

procedure InitializeWizard;
var Unsupported: String;
begin
  ServiceNames := TStringList.Create;
  PowerShell := ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe');
  ExtractTemporaryFile('install-dbshield.ps1');
  ScriptPath := ExpandConstant('{tmp}\install-dbshield.ps1');

  InstancesPage := CreateInputOptionPage(wpWelcome, 'Instancias de MySQL',
    'Elija dónde se instalará DB-Shield.',
    'DB-Shield se instala dentro del motor: revisa cada consulta antes de ejecutarla y bloquea las peligrosas.', False, True);
  LoadInstances(Unsupported);
  if ServiceNames.Count = 0 then
    InstancesPage.SubCaptionLabel.Caption := 'No se encontró ningún servicio de MySQL 8.0, 8.4 o 9.x en este equipo.' + Unsupported
  else if Unsupported <> '' then
    InstancesPage.SubCaptionLabel.Caption := InstancesPage.SubCaptionLabel.Caption + #13#10 + 'No compatibles:' + Unsupported;

  PanelPage := CreateInputQueryPage(InstancesPage.ID, 'Panel de DB-Shield',
    'Clave de esta base (opcional).',
    'Con la clave, las alertas llegan al panel (Protección → Instalar DB-Shield en mi motor). ' +
    'Sin clave, DB-Shield protege igual y guarda los eventos en disco. Si ya había una clave, se conserva.');
  PanelPage.Add('Clave (dba_...):', False);
  PanelPage.Add('URL del panel:', False);
  PanelPage.Values[0] := ParamOr('KEY', '');
  PanelPage.Values[1] := ParamOr('URL', 'https://db-shield.lat');

  ModePage := CreateInputOptionPage(PanelPage.ID, 'Modo de protección', '¿Qué hace DB-Shield con una consulta peligrosa?', '', True, False);
  ModePage.Add('Bloquearla (recomendado)');
  ModePage.Add('Solo detectarla y avisar');
  if Lowercase(ParamOr('MODE', 'block')) = 'detect' then ModePage.SelectedValueIndex := 1
  else ModePage.SelectedValueIndex := 0;

  AuthPage := CreateInputQueryPage(ModePage.ID, 'Administrador de MySQL',
    'Cuenta con permiso para instalar plugins.',
    'Se usa una sola vez para ejecutar INSTALL PLUGIN y verificar la protección. No se guarda. ' +
    'Los usuarios de la lista de exentos (por defecto root) no se revisan: su aplicación debe usar otro usuario.');
  AuthPage.Add('Usuario:', False);
  AuthPage.Add('Contraseña:', True);
  AuthPage.Add('Usuarios exentos (separados por comas):', False);
  AuthPage.Values[0] := ParamOr('ADMINUSER', 'root');
  AuthPage.Values[1] := ParamOr('ADMINPASSWORD', '');
  AuthPage.Values[2] := ParamOr('EXEMPT', 'root');
end;

function SelectedServices: String;
var I: Integer;
begin
  Result := '';
  for I := 0 to ServiceNames.Count - 1 do
    if InstancesPage.Values[I] then begin
      if Result <> '' then Result := Result + ',';
      Result := Result + ServiceNames[I];
    end;
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var Key: String;
begin
  Result := True;
  if (CurPageID = InstancesPage.ID) and (SelectedServices = '') then begin
    MsgBox('Elija al menos una instancia de MySQL.', mbError, MB_OK);
    Result := False;
  end;
  if CurPageID = PanelPage.ID then begin
    Key := Trim(PanelPage.Values[0]);
    if (Key <> '') and ((Copy(Key, 1, 4) <> 'dba_') or (Length(Key) <> 47)) then begin
      MsgBox('La clave debe empezar por dba_ y tener 47 caracteres.', mbError, MB_OK);
      Result := False;
    end;
    if Copy(Trim(PanelPage.Values[1]), 1, 8) <> 'https://' then begin
      MsgBox('La URL del panel debe empezar por https://', mbError, MB_OK);
      Result := False;
    end;
  end;
  if (CurPageID = AuthPage.ID) and (Trim(AuthPage.Values[0]) = '') then begin
    MsgBox('Indique el usuario administrador de MySQL.', mbError, MB_OK);
    Result := False;
  end;
end;

function ShouldSkipPage(PageID: Integer): Boolean;
begin
  Result := False;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var Json, Params, Log, Mode: String; Code: Integer; Lines: TArrayOfString;
begin
  if CurStep <> ssPostInstall then Exit;
  if ModePage.SelectedValueIndex = 0 then Mode := 'block' else Mode := 'detect';
  Log := ExpandConstant('{app}\instalacion.log');
  DeleteFile(Log);
  Params := ExpandConstant('{tmp}\parametros.json');
  Json := '{"Action":"Install","Service":' + JsonText(SelectedServices) +
    ',"AgentKey":' + JsonText(Trim(PanelPage.Values[0])) +
    ',"ControlUrl":' + JsonText(Trim(PanelPage.Values[1])) +
    ',"Mode":' + JsonText(Mode) +
    ',"ExemptUsers":' + JsonText(Trim(AuthPage.Values[2])) +
    ',"AdminUser":' + JsonText(Trim(AuthPage.Values[0])) +
    ',"AdminPassword":' + JsonText(AuthPage.Values[1]) +
    ',"LogFile":' + JsonText(Log) + '}';
  SetArrayLength(Lines, 1);
  Lines[0] := Json;
  SaveStringsToUTF8File(Params, Lines, False);
  WizardForm.StatusLabel.Caption := 'Instalando el plugin en MySQL y verificando la protección...';
  Exec(PowerShell, '-NoProfile -ExecutionPolicy Bypass -File "' + ExpandConstant('{app}\install-dbshield.ps1') +
       '" -ParamsFile "' + Params + '"', '', SW_HIDE, ewWaitUntilTerminated, Code);
  DeleteFile(Params);
  SaveStringToFile(ExpandConstant('{app}\instancias.txt'), SelectedServices, False);
  SaveStringToFile(ExpandConstant('{app}\usuario-admin.txt'), Trim(AuthPage.Values[0]), False);
  if Code <> 0 then
    MsgBox('DB-Shield no se pudo instalar en todas las instancias (código ' + IntToStr(Code) + ').' + #13#10 +
           'Revise el detalle en:' + #13#10 + Log, mbError, MB_OK);
end;

procedure CurPageChanged(CurPageID: Integer);
var Lines: TArrayOfString; I: Integer; Text: String;
begin
  if CurPageID <> wpFinished then Exit;
  if LoadStringsFromFile(ExpandConstant('{app}\instalacion.log'), Lines) then begin
    Text := '';
    for I := 0 to GetArrayLength(Lines) - 1 do
      if (Pos('[OK]', Lines[I]) > 0) or (Pos('[ERROR]', Lines[I]) > 0) then
        Text := Text + Trim(Copy(Lines[I], Pos(']', Lines[I]) + 1, Length(Lines[I]))) + #13#10;
    WizardForm.FinishedLabel.Caption := Text + #13#10 + 'Detalle: ' + ExpandConstant('{app}\instalacion.log');
  end;
end;

function ReadSaved(const FileName, Default: String): String;
var S: AnsiString;
begin
  if LoadStringFromFile(ExpandConstant('{app}\' + FileName), S) then Result := Trim(String(S)) else Result := Default;
end;

function GetSavedServices(Param: String): String;
begin
  Result := ReadSaved('instancias.txt', '');
end;

function GetSavedAdminUser(Param: String): String;
begin
  Result := ReadSaved('usuario-admin.txt', 'root');
end;

{ Desatendida: no se pregunta la contraseña (la consola quedaría esperando). }
function GetUninstallFlags(Param: String): String;
begin
  if UninstallSilent then Result := '-NoPrompt' else Result := '';
end;

{ /ADMINPASSWORD= se pasa al script por el entorno, no por la línea de comandos. }
function InitializeUninstall: Boolean;
var Found: Boolean; Pass: String;
begin
  Pass := CmdParam('ADMINPASSWORD', Found);
  if Found then SetEnvironmentVariable('DBSHIELD_ADMIN_PASSWORD', Pass);
  Result := True;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usPostUninstall then begin
    DeleteFile(ExpandConstant('{app}\instancias.txt'));
    DeleteFile(ExpandConstant('{app}\usuario-admin.txt'));
    DeleteFile(ExpandConstant('{app}\instalacion.log'));
    DeleteFile(ExpandConstant('{app}\desinstalacion.log'));
    RemoveDir(ExpandConstant('{app}'));
  end;
end;
