[CmdletBinding()]
param(
    # A published, self-contained Pairly.Windows.
    [Parameter(Mandatory = $true)]
    [string] $AppDirectory
)

# Puts Pairly Remote, the optional service that unlocks the PC from the phone, next to the Windows app. Both use the same .NET
# files, so this adds well under a megabyte. The Store package goes without: packaged apps can't install a service.

$ErrorActionPreference = 'Stop'

$project = [System.IO.Path]::Combine($PSScriptRoot, '..', 'src', 'windows', 'Pairly.Remote', 'Pairly.Remote.csproj')
$staging = [System.IO.Path]::Combine([System.IO.Path]::GetTempPath(), 'pairly-remote-' + [guid]::NewGuid().ToString('N'))
try {
    & dotnet publish $project --configuration Release --runtime win-x64 --self-contained true --output $staging -p:DebugType=None -p:DebugSymbols=false
    if ($LASTEXITCODE -ne 0) {
        throw "dotnet publish of Pairly Remote failed with exit code $LASTEXITCODE."
    }

    $added = 0
    foreach ($file in Get-ChildItem -LiteralPath $staging -File) {
        $target = [System.IO.Path]::Combine($AppDirectory, $file.Name)
        if (-not (Test-Path -LiteralPath $target)) {
            Copy-Item -LiteralPath $file.FullName -Destination $target
            $added += $file.Length
        }
        elseif ((Get-FileHash -LiteralPath $target).Hash -ne (Get-FileHash -LiteralPath $file.FullName).Hash) {
            # Only one of the two can be there, and the other program would not start.
            throw "$($file.Name) differs between Pairly and Pairly Remote."
        }
    }
    Write-Host ("Pairly Remote: {0:N0} bytes added" -f $added)
}
finally {
    if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Recurse -Force }
}
