# Build the managed-token fix against the 9.3.18 dependency set.
$ErrorActionPreference = 'Stop'
$release = '9feaed021173e3bcea2e403f50d75aaef6869e5c'
$patch = 'src/main/java/com/approok/security/AbstractJWTAuthProvider.java'
$baseline = git -C $PSScriptRoot show "${release}:wilabs-security/pom.xml"
if ($LASTEXITCODE -ne 0) { throw 'The WiLabs 9.3.18 release POM is required.' }
git -C $PSScriptRoot diff --quiet $release -- src ":(exclude)$patch"
if ($LASTEXITCODE -ne 0) { throw 'Other security sources differ from the 9.3.18 release.' }
$extraSources = git -C $PSScriptRoot ls-files --others -- src
if ($LASTEXITCODE -ne 0 -or $extraSources) { throw 'Unexpected security source files.' }
$patchBlob = git -C $PSScriptRoot hash-object "--path=$patch" -- $patch
if ($LASTEXITCODE -ne 0 -or $patchBlob -ne 'b5907a508bb91e2139bffff04d5a303265e3ed7e') {
    throw 'The managed-token source does not match the 9.3.18.1 patch.'
}

[xml]$pom = $baseline -join [Environment]::NewLine
$pom.project.version = '9.3.18.1'
$directory = $pom.CreateElement('directory', $pom.DocumentElement.NamespaceURI)
$directory.InnerText = 'target/security-9.3.18.1'
[void]$pom.project.build.AppendChild($directory)

# A POM next to src uses the ordinary Maven source/resource layout.
$buildFile = Join-Path $PSScriptRoot ('.security-patch-' + [guid]::NewGuid().ToString('N') + '.xml')
try {
    $pom.Save($buildFile)
    & mvn -B -f $buildFile clean install
    if ($LASTEXITCODE -ne 0) { throw 'The local WiLabs security installation failed.' }
} finally {
    if (Test-Path -LiteralPath $buildFile) { Remove-Item -LiteralPath $buildFile }
}
