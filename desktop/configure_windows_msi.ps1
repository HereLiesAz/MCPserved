param([Parameter(Mandatory = $true)][string]$Msi, [switch]$VerifyOnly)

$ErrorActionPreference = 'Stop'
$installer = $database = $select = $property = $write = $null
try {
    $installer = New-Object -ComObject WindowsInstaller.Installer
    $database = $installer.OpenDatabase((Resolve-Path -LiteralPath $Msi).Path, [int](-not $VerifyOnly))
    $select = $database.OpenView('SELECT `Value` FROM `Property` WHERE `Property` = ''REINSTALLMODE''')
    $select.Execute()
    $property = $select.Fetch()
    $select.Close()
    if ($VerifyOnly) {
        if ($null -eq $property -or $property.StringData(1) -ne 'amus') {
            throw "Windows Installer package is missing its upgrade file-copy policy."
        }
        return
    }

    # Force private app files to be copied while retaining default registry and shortcut handling.
    $query = if ($null -ne $property) {
        'UPDATE `Property` SET `Value` = ''amus'' WHERE `Property` = ''REINSTALLMODE'''
    } else {
        'INSERT INTO `Property` (`Property`, `Value`) VALUES (''REINSTALLMODE'', ''amus'')'
    }
    $write = $database.OpenView($query)
    $write.Execute()
    $write.Close()
    $database.Commit()
} finally {
    foreach ($item in @($write, $property, $select, $database, $installer)) {
        if ($null -ne $item) {
            [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($item)
        }
    }
}
