param([ValidateSet('protect', 'unprotect')][string]$Action)
$ErrorActionPreference = 'Stop'
try {
    Add-Type -AssemblyName System.Security
    $encodedInput = [Console]::In.ReadToEnd()
    $inputBytes = [Convert]::FromBase64String($encodedInput)
    $scope = [System.Security.Cryptography.DataProtectionScope]::CurrentUser
    if ($Action -eq 'protect') {
        $outputBytes = [System.Security.Cryptography.ProtectedData]::Protect($inputBytes, $null, $scope)
    } else {
        $outputBytes = [System.Security.Cryptography.ProtectedData]::Unprotect($inputBytes, $null, $scope)
    }
    [Console]::Out.Write([Convert]::ToBase64String($outputBytes))
    [Array]::Clear($inputBytes, 0, $inputBytes.Length)
    [Array]::Clear($outputBytes, 0, $outputBytes.Length)
} catch {
    [Console]::Error.Write('DPAPI operation failed')
    exit 1
}
