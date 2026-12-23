# Takes the "delete the whole install folder" step out of a jpackage MSI.
#
# jpackage records INSTALLDIR in the registry at install time and, when that version is later
# removed, recursively deletes the recorded folder. An update removes the old version, so every
# update did it too. Someone who installed into a folder that already held other files (D:\Games)
# lost all of them.
#
# The MSI already lists every file it installs, so Windows Installer removes the app without this.
# Two things change here:
#   1. This MSI no longer records or deletes the folder.
#   2. Versions installed before this fix still carry the record, and it is their own uninstall that
#      acts on it. upgrade.dll erases those records, and only then is the old version removed.
#
# Every identifier is read from the MSI, so the release and Debug apps each touch only their own.
# Anything that does not look as expected stops the build rather than shipping an unsafe installer.
param(
    [Parameter(Mandatory)][string]$Msi,
    [Parameter(Mandatory)][string]$UpgradeDll
)

$ErrorActionPreference = 'Stop'
$installer = New-Object -ComObject WindowsInstaller.Installer
$database = $installer.OpenDatabase($Msi, 1)

function Invoke-Query([string]$Sql, [int]$Columns = 0, $Record = $null) {
    $view = $database.OpenView($Sql)
    try {
        if ($null -eq $Record) { [void]$view.Execute() } else { [void]$view.Execute($Record) }
        if ($Columns -eq 0) { return }
        while ($row = $view.Fetch()) {
            $values = for ([int]$i = 1; $i -le $Columns; $i++) {
                $index = New-Object 'object[]' 1
                $index[0] = $i
                [string][System.__ComObject].InvokeMember('StringData', 'GetProperty', $null, $row, $index)
            }
            , @($values)
        }
    } catch {
        throw "MSI query failed: $Sql. $($_.Exception.Message)"
    } finally {
        [void]$view.Close()
    }
}

function Get-OnlyRow([string]$Sql, [int]$Columns) {
    $rows = @(Invoke-Query $Sql $Columns)
    if ($rows.Count -ne 1) { throw "Expected one row, got $($rows.Count): $Sql" }
    # Unrolled, so one column gives a string and several can be assigned in one go.
    $rows[0]
}

function Assert-Sequence([string]$Action, [int]$Expected) {
    $actual = (Get-OnlyRow "SELECT ``Sequence`` FROM ``InstallExecuteSequence`` WHERE ``Action`` = '$Action'" 1)
    if ($actual -ne "$Expected") { throw "Expected $Action at $Expected, found $actual" }
}

# --- What jpackage wrote --------------------------------------------------------------------

$version = (Get-OnlyRow 'SELECT `Value` FROM `Property` WHERE `Property` = ''ProductVersion''' 1)
$component, $property = Get-OnlyRow 'SELECT `Component_`, `Property` FROM `WixRemoveFolderEx`' 2
$root, $key, $name, $value = Get-OnlyRow "SELECT ``Root``, ``Key``, ``Name``, ``Value`` FROM ``Registry`` WHERE ``Component_`` = '$component'" 4
$signature = (Get-OnlyRow "SELECT ``Signature_`` FROM ``AppSearch`` WHERE ``Property`` = '$property'" 1)

if ($root -ne '2' -or $name -cne $property -or $value -cne '[INSTALLDIR]') {
    throw "Unexpected install folder record: root=$root name=$name value=$value"
}
$suffix = "\$version"
if (!$key.EndsWith($suffix, [StringComparison]::Ordinal)) { throw "Unexpected registry key $key for $version" }
$productKey = $key.Substring(0, $key.Length - $suffix.Length)
if ($productKey -notmatch '^Software\\[^\\|\[\]]+\\[^\\|\[\]]+$') { throw "Unexpected product key $productKey" }
$wixActions = @(Invoke-Query 'SELECT `Action` FROM `CustomAction` WHERE `Source` = ''WixCA''' 1 | ForEach-Object { $_[0] })
if ($wixActions.Count -ne 1 -or $wixActions[0] -cne 'WixRemoveFoldersEx') { throw "Unexpected WixCA actions: $wixActions" }
Assert-Sequence 'InstallInitialize' 1500
Assert-Sequence 'ProcessComponents' 1600

# --- 1. This version neither records nor deletes the folder ---------------------------------

Invoke-Query 'DELETE FROM `InstallExecuteSequence` WHERE `Action` = ''WixRemoveFoldersEx'''
Invoke-Query 'DELETE FROM `CustomAction` WHERE `Action` = ''WixRemoveFoldersEx'''
Invoke-Query 'DELETE FROM `Binary` WHERE `Name` = ''WixCA'''
Invoke-Query 'DROP TABLE `WixRemoveFolderEx`'
Invoke-Query "DELETE FROM ``AppSearch`` WHERE ``Property`` = '$property'"
Invoke-Query "DELETE FROM ``RegLocator`` WHERE ``Signature_`` = '$signature'"
Invoke-Query "DELETE FROM ``Registry`` WHERE ``Component_`` = '$component'"
Invoke-Query "DELETE FROM ``FeatureComponents`` WHERE ``Component_`` = '$component'"
Invoke-Query "DELETE FROM ``Component`` WHERE ``Component`` = '$component'"

# --- 2. Erase the records of older versions, then remove them -------------------------------

$binary = $installer.CreateRecord(2)
$nameField = New-Object 'object[]' 2
$nameField[0] = 1
$nameField[1] = 'NuvioUpgradeGuard'
[void][System.__ComObject].InvokeMember('StringData', 'SetProperty', $null, $binary, $nameField)
[void]$binary.SetStream(2, $UpgradeDll)
Invoke-Query 'INSERT INTO `Binary` (`Name`, `Data`) VALUES (?, ?)' 0 $binary

# 51 sets a property. 3073 is a DLL call that runs elevated, inside the install transaction; such a
# call can read nothing but the property named after it. A failure there stops the install.
Invoke-Query "INSERT INTO ``CustomAction`` (``Action``, ``Type``, ``Source``, ``Target``) VALUES ('SetForgetInstallFolders', 51, 'ForgetInstallFolders', '$productKey|$property')"
Invoke-Query 'INSERT INTO `CustomAction` (`Action`, `Type`, `Source`, `Target`) VALUES (''ForgetInstallFolders'', 3073, ''NuvioUpgradeGuard'', ''ForgetInstallFolders'')'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''SetForgetInstallFolders'', ''NOT Installed'', 1505)'
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''ForgetInstallFolders'', ''NOT Installed'', 1510)'
# Runs what is queued so far, so the records are gone before the old version is removed.
Invoke-Query 'INSERT INTO `InstallExecuteSequence` (`Action`, `Condition`, `Sequence`) VALUES (''InstallExecute'', ''NOT Installed'', 1520)'
Invoke-Query 'UPDATE `InstallExecuteSequence` SET `Sequence` = 1530 WHERE `Action` = ''RemoveExistingProducts'''

# The old version used to be gone before Windows Installer compared files. Now it is still there, and
# a file it holds in a higher version would be skipped as "already newer" and then removed with it.
# "a" installs every file regardless of version.
if (@(Invoke-Query 'SELECT `Value` FROM `Property` WHERE `Property` = ''REINSTALLMODE''' 1).Count) { throw 'REINSTALLMODE is already set' }
Invoke-Query 'INSERT INTO `Property` (`Property`, `Value`) VALUES (''REINSTALLMODE'', ''amus'')'

# --- Check the result -----------------------------------------------------------------------

Assert-Sequence 'SetForgetInstallFolders' 1505
Assert-Sequence 'ForgetInstallFolders' 1510
Assert-Sequence 'InstallExecute' 1520
Assert-Sequence 'RemoveExistingProducts' 1530
$leftovers = @(
    Invoke-Query 'SELECT `Action` FROM `CustomAction`' 1 | ForEach-Object { $_[0] } | Where-Object { $_ -match 'RemoveFolder' }
    Invoke-Query 'SELECT `Name` FROM `Registry`' 1 | ForEach-Object { $_[0] } | Where-Object { $_ -like 'RM_RF*' }
    Invoke-Query 'SELECT `Name` FROM `_Tables`' 1 | ForEach-Object { $_[0] } | Where-Object { $_ -like 'WixRemoveFolder*' }
    Invoke-Query 'SELECT `FileName` FROM `RemoveFile` WHERE `FileName` IS NOT NULL' 1 | ForEach-Object { $_[0] }
)
if ($leftovers.Count) { throw "The installer can still delete files it did not install: $leftovers" }

[void]$database.Commit()
Write-Host "Install folder cleanup removed; older records under HKLM\$productKey are erased on upgrade."
