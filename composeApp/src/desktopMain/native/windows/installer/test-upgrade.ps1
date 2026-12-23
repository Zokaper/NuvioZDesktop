# Installs, updates and uninstalls the real MSIs in a folder that also holds someone else's files,
# and checks that those files survive. Changes the machine, so it only runs on a hosted CI runner.
param(
    [Parameter(Mandatory)][string]$Msi,       # the MSI under test
    [Parameter(Mandatory)][string]$Previous   # a published MSI of the same app, with a lower version
)

$ErrorActionPreference = 'Stop'
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted') { throw 'This test only runs on a GitHub-hosted runner.' }

$installer = New-Object -ComObject WindowsInstaller.Installer
function Read-Msi([string]$Path, [string]$Sql, [int]$Columns) {
    $database = $installer.OpenDatabase($Path, 0)
    $view = $database.OpenView($Sql)
    [void]$view.Execute()
    while ($row = $view.Fetch()) {
        $values = for ([int]$i = 1; $i -le $Columns; $i++) {
            $index = New-Object 'object[]' 1
            $index[0] = $i
            [string][System.__ComObject].InvokeMember('StringData', 'GetProperty', $null, $row, $index)
        }
        $values -join "`t"
    }
    [void]$view.Close()
}
function Read-Property([string]$Path, [string]$Name) {
    Read-Msi $Path "SELECT ``Value`` FROM ``Property`` WHERE ``Property`` = '$Name'" 1
}

$name = Read-Property $Msi 'ProductName'
if ((Read-Property $Previous 'UpgradeCode') -ne (Read-Property $Msi 'UpgradeCode')) { throw 'These MSIs are different apps.' }
$registry = "HKLM:\SOFTWARE\Nuvio Media\$name"
if (Test-Path -LiteralPath $registry) { throw "$name is already installed." }

$root = Join-Path $env:RUNNER_TEMP "MSI test $([guid]::NewGuid())"
$shared = "$root\Games"
$outside = "$root\Outside"
$exe = "$shared\$name.exe"
$theirs = @("$shared\save.txt", "$shared\Other Game\data.bin", "$shared\app\mine.txt", "$outside\linked.txt")

function Invoke-Installer([string]$Operation, [string]$Package, [string]$Step, [string]$Folder = '', [int]$Expected = 0) {
    $log = "$root\$Step.log"
    $arguments = @($Operation, "`"$Package`"", '/qn', '/norestart', '/l*v', "`"$log`"")
    if ($Folder) { $arguments += "INSTALLDIR=`"$Folder`"" }
    $process = Start-Process msiexec.exe -ArgumentList $arguments -PassThru -Wait
    if ($process.ExitCode -ne $Expected) {
        Get-Content -LiteralPath $log -Tail 120
        throw "$Step returned $($process.ExitCode), expected $Expected"
    }
    Write-Host "ok: $Step (exit $Expected)"
}
function Add-TheirFiles {
    foreach ($file in $theirs) {
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($file))
        [IO.File]::WriteAllText($file, 'keep')
    }
    if (!(Test-Path -LiteralPath "$shared\link")) {
        New-Item -ItemType Junction -Path "$shared\link" -Target $outside | Out-Null
    }
}
function Assert-TheirFiles([string]$Step) {
    foreach ($file in $theirs) {
        if (!(Test-Path -LiteralPath $file) -or [IO.File]::ReadAllText($file) -cne 'keep') { throw "$Step touched $file" }
    }
    Write-Host "ok: other files survived $Step"
}
function Get-FolderRecords {
    @(Get-ChildItem -LiteralPath $registry -ErrorAction SilentlyContinue |
        Where-Object { @($_.GetValueNames()) -like 'RM_RF*' })
}
function Assert-AppComplete([string]$Folder) {
    $expected = @{}
    foreach ($row in Read-Msi $Msi 'SELECT `File`, `FileName`, `FileSize` FROM `File`' 3) {
        $file, $fileName, $size = $row -split "`t"
        $long = ($fileName -split '\|')[-1]
        $expected["$long`t$size"] = 1 + [int]$expected["$long`t$size"]
    }
    $found = @{}
    Get-ChildItem -LiteralPath $Folder -Recurse -File | ForEach-Object {
        $id = "$($_.Name)`t$($_.Length)"
        $found[$id] = 1 + [int]$found[$id]
    }
    $missing = @($expected.Keys | Where-Object { [int]$found[$_] -lt $expected[$_] })
    if ($missing.Count) { throw "$($missing.Count) of $($expected.Count) app files are missing or wrong: $($missing | Select-Object -First 8)" }
    Write-Host "ok: all $($expected.Count) app files are in place"
}

New-Item -ItemType Directory -Path $shared, $outside -Force | Out-Null

Invoke-Installer /i $Previous 'install-previous' $shared
Add-TheirFiles
if (@(Get-FolderRecords).Count) {
    # The bug itself, so that a pass below means something: the old version alone does delete them.
    Invoke-Installer /x $Previous 'uninstall-previous'
    if (Test-Path -LiteralPath $theirs[0]) { throw 'The previous version was expected to delete the folder; this test proves nothing.' }
    Write-Host 'ok: confirmed the previous version deletes files it did not install'
    Invoke-Installer /i $Previous 'reinstall-previous' $shared
    Add-TheirFiles

    # If the record cannot be erased, the update must stop and leave everything alone.
    $version = Read-Property $Previous 'ProductVersion'
    $key = [Microsoft.Win32.Registry]::LocalMachine.OpenSubKey("SOFTWARE\Nuvio Media\$name\$version", 'ReadWriteSubTree', 'ReadKey, ChangePermissions')
    $acl = $key.GetAccessControl()
    $original = $acl.GetSecurityDescriptorBinaryForm()
    $everyone = New-Object Security.Principal.SecurityIdentifier 'S-1-1-0'
    $acl.AddAccessRule((New-Object Security.AccessControl.RegistryAccessRule $everyone, 'SetValue', 'Deny'))
    $key.SetAccessControl($acl)
    try {
        Invoke-Installer /i $Msi 'blocked-update' $shared 1603
    } finally {
        $acl.SetSecurityDescriptorBinaryForm($original, 'Access')
        $key.SetAccessControl($acl)
        $key.Dispose()
    }
    Assert-TheirFiles 'a blocked update'
    if (!(Test-Path -LiteralPath $exe)) { throw 'A blocked update removed the installed version.' }
}

# A file the old version holds in a higher version than ours must still be replaced, not lost.
Copy-Item -LiteralPath "$env:WINDIR\System32\notepad.exe" -Destination $exe -Force

Invoke-Installer /i $Msi 'update-in-place' $shared
Assert-TheirFiles 'an update in place'
Assert-AppComplete $shared
if (@(Get-FolderRecords).Count) { throw 'The update left an install folder record behind.' }

Invoke-Installer /x $Msi 'uninstall'
Assert-TheirFiles 'an uninstall'
if (Test-Path -LiteralPath $exe) { throw 'The uninstall left the app behind.' }

Invoke-Installer /i $Previous 'install-previous-again' $shared
Invoke-Installer /i $Msi 'update-to-new-folder' "$root\New Folder"
Assert-TheirFiles 'an update into another folder'
if (Test-Path -LiteralPath $exe) { throw 'The update left the old version behind.' }
Assert-AppComplete "$root\New Folder"
Invoke-Installer /x $Msi 'final-uninstall'
Write-Host 'Passed.'
