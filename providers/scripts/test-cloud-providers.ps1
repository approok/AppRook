#Requires -Version 7.5
[CmdletBinding()]
param(
    [string] $Provider,
    [string] $Java,
    [string] $ExpectedSha,
    [string] $Stage = 'Local'
)

# The offline suite loads these same checks without starting a provider.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-CloudCondition([bool] $Valid) {
    if (!$Valid) { throw 'Cloud check failed' }
}

function Assert-CloudReport([string] $Path, [string] $Provider, [int] $Java, [int] $ExitCode) {
    Assert-CloudCondition ($ExitCode -eq 0 -and $Java -eq 21 -and [IO.File]::Exists($Path))
    $name = switch -CaseSensitive ($Provider) {
        bigquery { 'BigQuery' }
        snowflake { 'Snowflake' }
        default { throw 'Unknown provider' }
    }
    $class = "com.approok.provider.$($name)ProviderIT"
    Assert-CloudCondition ([IO.Path]::GetFileName($Path) -ceq "TEST-$class.xml")
    $settings = [Xml.XmlReaderSettings]::new()
    $settings.DtdProcessing = 'Prohibit'
    $settings.XmlResolver = $null
    $settings.MaxCharactersInDocument = 16777216
    $raw = [CloudFiles]::Read($Path, $false, 16777216)
    $reader = [Xml.XmlReader]::Create([IO.StringReader]::new($raw), $settings)
    $doc = [Xml.XmlDocument]::new()
    $doc.XmlResolver = $null
    try { $doc.Load($reader) } finally { $reader.Dispose() }
    $suite = $doc.DocumentElement
    Assert-CloudCondition ($suite.LocalName -ceq 'testsuite' -and $suite.GetAttribute('name') -ceq $class -and
        $suite.GetAttribute('tests') -ceq '2' -and $suite.SelectNodes('.//testcase').Count -eq 2 -and
        $suite.SelectNodes('.//failure|.//error|.//skipped|.//testsuite').Count -eq 0)
    foreach ($field in 'errors','failures','skipped') {
        Assert-CloudCondition ($suite.GetAttribute($field) -ceq '0')
    }
    $versions = $suite.SelectNodes("properties/property[@name='java.version']")
    Assert-CloudCondition ($versions.Count -eq 1 -and $versions[0].GetAttribute('value') -cmatch "\A$Java(?:\.|\z)")
    foreach ($index in 1,2) {
        $cases = $suite.SelectNodes("testcase[@name='builderExecutesBoundOrderedPages(boolean)[$index]']")
        Assert-CloudCondition ($cases.Count -eq 1 -and $cases[0].GetAttribute('classname') -ceq $class)
        $logs = $cases[0].SelectNodes('system-out')
        $mode = if ($index -eq 1) { 'false' } else { 'true' }
        $line = "$name live smoke passed (prefill=$mode, page IDs=2,3, pool closed)"
        Assert-CloudCondition ($logs.Count -eq 1 -and
            @($logs[0].InnerText -split '\r?\n' | Where-Object { $_ -ceq $line }).Count -eq 1)
    }
    Assert-CloudCondition ([regex]::Matches($suite.InnerText, 'live smoke passed').Count -eq 2)
}

function Assert-CloudContext($Context) {
    Assert-CloudCondition ($Context.event_name -ceq 'workflow_dispatch' -and
        $Context.repository -ceq 'approok/AppRook' -and $Context.ref -ceq 'refs/heads/main' -and
        $Context.sha -cmatch '\A[a-f0-9]{40}\z' -and $Context.sha -ceq $Context.expected_sha -and
        $Context.workflow_sha -ceq $Context.sha -and $Context.provider -cin 'bigquery','snowflake' -and
        $Context.run_id -cmatch '\A[1-9][0-9]*\z' -and $Context.run_attempt -ceq '1' -and
        $Context.debug -is [bool] -and !$Context.debug)
}

function Assert-CloudPreflight($Context, $Environment, [array] $Pages) {
    Assert-CloudContext $Context
    $policy = $Environment.deployment_branch_policy
    Assert-CloudCondition ($Environment.name -ceq "$($Context.provider)-live" -and
        $policy.protected_branches -is [bool] -and !$policy.protected_branches -and
        $policy.custom_branch_policies -is [bool] -and $policy.custom_branch_policies)
    $rules = @($Environment.protection_rules | Where-Object { $_.type -ceq 'required_reviewers' })
    Assert-CloudCondition ($rules.Count -eq 1 -and $rules[0].prevent_self_review -is [bool] -and
        $rules[0].prevent_self_review -and $rules[0].reviewers -is [array] -and $rules[0].reviewers.Count -gt 0)
    foreach ($entry in $rules[0].reviewers) {
        Assert-CloudCondition ($entry.type -cin 'User','Team' -and $entry.reviewer.id -is [ValueType] -and
            $entry.reviewer.id -isnot [bool] -and [string]$entry.reviewer.id -cmatch '\A[1-9][0-9]*\z')
    }
    Assert-CloudCondition ($Pages.Count -eq 1 -and $Pages[0].total_count -is [ValueType] -and
        $Pages[0].total_count -isnot [bool] -and $Pages[0].total_count -eq 1)
    $branches = $Pages[0].branch_policies
    Assert-CloudCondition ($branches -is [array] -and $branches.Count -eq 1 -and
        $branches[0].type -ceq 'branch' -and $branches[0].name -ceq 'main')
}

function Assert-CloudResults($Context, $Preflight, $Jobs) {
    Assert-CloudContext $Context
    $selected = $Context.provider
    $other = if ($selected -ceq 'bigquery') { 'snowflake' } else { 'bigquery' }
    Assert-CloudCondition ($Preflight.result -ceq 'success' -and $Jobs[$selected].result -ceq 'success' -and
        $Jobs[$other].result -ceq 'skipped' -and $Jobs[$other].outputs.Count -eq 0 -and
        $Jobs[$selected].outputs.Count -eq 1)
    foreach ($key in 'sha','provider','run_id','run_attempt') {
        Assert-CloudCondition ($Preflight[$key] -ceq $Context[$key])
    }
    $expected = "$($Context.run_id)|1|$selected|$($Context.sha)|21|2/2"
    Assert-CloudCondition ($Jobs[$selected].outputs['result_21'] -ceq $expected)
}

function Get-CloudContext {
    return @{
        event_name = $env:GITHUB_EVENT_NAME; repository = $env:GITHUB_REPOSITORY; ref = $env:GITHUB_REF
        sha = $env:GITHUB_SHA; expected_sha = $env:EXPECTED_SHA; workflow_sha = $env:GITHUB_WORKFLOW_SHA
        provider = $env:SELECTED_PROVIDER; run_id = $env:GITHUB_RUN_ID; run_attempt = $env:GITHUB_RUN_ATTEMPT
        debug = [bool]($env:RUNNER_DEBUG -or $env:ACTIONS_STEP_DEBUG -or $env:ACTIONS_RUNNER_DEBUG)
    }
}

function Invoke-CloudPreflight {
    $context = Get-CloudContext
    Assert-CloudContext $context
    $url = "https://api.github.com/repos/approok/AppRook/environments/$($context.provider)-live"
    $headers = @{ 'X-GitHub-Api-Version' = '2026-03-10'; Accept = 'application/vnd.github+json' }
    $data = foreach ($suffix in '', '/deployment-branch-policies?per_page=100') {
        # Exactly one rule must fit on the first page. Any pagination is ambiguous.
        $response = Invoke-WebRequest -Uri ($url + $suffix) -Method Get -Headers $headers -MaximumRedirection 0 -ConnectionTimeoutSeconds 20 -OperationTimeoutSeconds 30
        Assert-CloudCondition ($response.StatusCode -eq 200 -and !$response.Headers.ContainsKey('Link'))
        $response.Content | ConvertFrom-Json -AsHashtable
    }
    Assert-CloudPreflight $context $data[0] @($data[1])
    foreach ($key in 'sha','provider','run_id','run_attempt') {
        [IO.File]::AppendAllText($env:GITHUB_OUTPUT, "$key=$($context[$key])" + [Environment]::NewLine)
    }
}

function Assert-BigQuerySelection([string] $Project, [string] $Location) {
    Assert-CloudCondition ($Project -cmatch '\A[a-z][a-z0-9-]{4,28}[a-z0-9]\z' -and $Location -cin 'EU','US')
}

function Assert-GoogleInputs($Inputs) {
    Assert-BigQuerySelection $Inputs.GCP_PROJECT_ID $Inputs.BIGQUERY_LOCATION
    $project = [regex]::Escape($Inputs.GCP_PROJECT_ID)
    Assert-CloudCondition ($Inputs.GCP_SERVICE_ACCOUNT -cmatch "\A[a-z][a-z0-9-]{4,28}[a-z0-9]@$project\.iam\.gserviceaccount\.com\z")
    $id = '(?!gcp-)[a-z0-9-]{4,32}'
    Assert-CloudCondition ($Inputs.GCP_WORKLOAD_IDENTITY_PROVIDER -cmatch
        "\Aprojects/[1-9][0-9]{0,18}/locations/global/workloadIdentityPools/$id/providers/$id\z")
}

function Write-GoogleMasks($Inputs) {
    Assert-GoogleInputs $Inputs
    $resource = $Inputs.GCP_WORKLOAD_IDENTITY_PROVIDER
    $email = $Inputs.GCP_SERVICE_ACCOUNT
    $values = @("https://iam.googleapis.com/$resource", "//iam.googleapis.com/$resource",
        "https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/$($email):generateAccessToken",
        $resource, $email, $email.Split('@')[0], $Inputs.GCP_PROJECT_ID, $Inputs.BIGQUERY_LOCATION) + $resource.Split('/')[1,5,7]
    foreach ($item in $values) {
        foreach ($form in $item, [Uri]::EscapeDataString($item),
                [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($item))) {
            Write-Output ('::add-mask::' + $form.Replace('%','%25'))
        }
    }
}


# Read credentials through the handle whose owner, type, permissions and link count were checked.
if (!('CloudFiles' -as [type])) {
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using Microsoft.Win32.SafeHandles;

public static class CloudFiles {
    [StructLayout(LayoutKind.Explicit, Size = 256)]
    struct Metadata {
        [FieldOffset(0)] public uint mask;
        [FieldOffset(16)] public uint links;
        [FieldOffset(20)] public uint owner;
        [FieldOffset(28)] public ushort mode;
        [FieldOffset(32)] public ulong inode;
    }
    [DllImport("libc")] static extern uint geteuid();
    [DllImport("libc")] static extern int statx(int fd, string path, int flags, uint mask, out Metadata result);
    [StructLayout(LayoutKind.Explicit, Size = 256)]
    struct Mount { [FieldOffset(0)] public long type; }
    [DllImport("libc")] static extern int fstatfs(int fd, out Mount mount);
    [DllImport("libc")] static extern int statfs(string path, out Mount mount);
    [DllImport("libc")] static extern int open(string path, int flags);
    [DllImport("libc")] public static extern uint umask(uint mask);
    [StructLayout(LayoutKind.Explicit, Size = 52)]
    struct HandleInfo {
        [FieldOffset(0)] public FileAttributes attributes;
        [FieldOffset(40)] public uint links;
    }
    [DllImport("kernel32.dll")] static extern bool GetFileInformationByHandle(SafeFileHandle file, out HandleInfo info);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    static extern SafeFileHandle CreateFile(string path, uint access, int sharing, IntPtr security, int mode, uint flags, IntPtr template);

    static void Require(bool valid) {
        if (!valid) throw new IOException("Untrusted file access");
    }

    static Metadata Stat(int fd, string path) {
        // Restrict the checkout and identity files to known local Linux filesystems.
        Mount mount;
        Require(IntPtr.Size == 8);
        Require((fd < 0 ? statfs(path, out mount) : fstatfs(fd, out mount)) == 0);
        Require(unchecked((uint)mount.type) is 0xef53 or 0x58465342 or 0x9123683e or 0x01021994 or 0x794c7630 or 0x2fc12fc1);
        Require(statx(fd, path, 0x1100, 15, out var result) == 0 && (result.mask & 15) == 15);
        return result;
    }

    static void Access(FileSystemSecurity acl, bool restricted, bool directory) {
        SecurityIdentifier self = WindowsIdentity.GetCurrent().User;
        bool inheritable = false;
        if (restricted) Require(self.Equals(acl.GetOwner(typeof(SecurityIdentifier))));
        foreach (FileSystemAccessRule rule in acl.GetAccessRules(true, true, typeof(SecurityIdentifier))) {
            if (rule.AccessControlType != AccessControlType.Allow) continue;
            if (rule.IdentityReference.Equals(self)) {
                if ((rule.InheritanceFlags & (InheritanceFlags)3) == (InheritanceFlags)3 &&
                        rule.PropagationFlags == 0) inheritable = true;
                continue;
            }
            Require(!restricted);
            var sid = (SecurityIdentifier)rule.IdentityReference;
            if (sid.IsWellKnown(WellKnownSidType.LocalSystemSid) || sid.IsWellKnown(WellKnownSidType.BuiltinAdministratorsSid) ||
                    sid.Value == "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464" ||
                    (rule.PropagationFlags & PropagationFlags.InheritOnly) != 0) continue;
            Require((rule.FileSystemRights & (FileSystemRights.DeleteSubdirectoriesAndFiles |
                FileSystemRights.ChangePermissions | FileSystemRights.TakeOwnership)) == 0);
        }
        if (directory && restricted) Require(inheritable);
    }

    public static void DirectoryPolicy(string path, bool restricted) {
        Require(Path.IsPathFullyQualified(path) && !path.StartsWith(@"\\"));
        var directory = new DirectoryInfo(path);
        Require(directory.Exists && directory.LinkTarget == null && (directory.Attributes & FileAttributes.ReparsePoint) == 0);
        if (OperatingSystem.IsWindows()) {
            Require(new DriveInfo(path).DriveType == DriveType.Fixed);
            Access(directory.GetAccessControl(), restricted, true);
        } else {
            var info = Stat(-100, directory.FullName);
            Require((info.mode & 0xf000) == 0x4000 && (info.owner == geteuid() || !restricted && info.owner == 0));
            Require(restricted ? (info.mode & 63) == 0 : (info.mode & 18) == 0 || (info.mode & 512) != 0);
        }
    }

    public static string Read(string path, bool tighten, int limit = 1048576) {
        Require(Path.IsPathFullyQualified(path) && !path.StartsWith(@"\\") && !path.Contains('\0'));
        SafeFileHandle fd;
        if (OperatingSystem.IsWindows()) {
            Require(path.IndexOf(':', 2) < 0);
            fd = CreateFile(path, tighten ? 0x80040000u : 0x80000000u, 1, IntPtr.Zero, 3, 0x00200000, IntPtr.Zero);
        } else {
            int file = open(path, 0xA0800); // close-on-exec, no-follow, nonblocking
            Require(file >= 0);
            fd = new SafeFileHandle(new IntPtr(file), true);
        }
        using (fd) {
            Require(!fd.IsInvalid);
            using var stream = new FileStream(fd, FileAccess.Read);
            if (OperatingSystem.IsWindows()) {
                Require(GetFileInformationByHandle(fd, out var info) && info.links == 1 &&
                    (info.attributes & (FileAttributes.Directory | FileAttributes.ReparsePoint | FileAttributes.Device)) == 0);
                if (tighten) {
                    var self = WindowsIdentity.GetCurrent().User;
                    var acl = stream.GetAccessControl();
                    Require(self.Equals(acl.GetOwner(typeof(SecurityIdentifier))));
                    acl.SetAccessRuleProtection(true, false);
                    foreach (FileSystemAccessRule entry in acl.GetAccessRules(true, false, typeof(SecurityIdentifier)))
                        acl.RemoveAccessRuleSpecific(entry);
                    acl.AddAccessRule(new FileSystemAccessRule(self, FileSystemRights.FullControl, AccessControlType.Allow));
                    stream.SetAccessControl(acl);
                }
                Access(stream.GetAccessControl(), true, false);
            } else {
                int file = fd.DangerousGetHandle().ToInt32();
                var info = Stat(file, "");
                Require((info.mode & 0xf000) == 0x8000 && info.links == 1 && info.owner == geteuid());
                if (tighten) File.SetUnixFileMode(fd, (UnixFileMode)384);
                Require((Stat(file, "").mode & 0xfff & ~384) == 0);
            }
            if (limit == 0) return ""; // Cleanup also covers a partially written federation file.
            Require(stream.Length > 0 && stream.Length <= limit);
            var bytes = new byte[stream.Length];
            stream.ReadExactly(bytes);
            return new UTF8Encoding(false, true).GetString(bytes);
        }
    }
}
'@
}

function Assert-CloudDirectory([string] $Path) {
    [CloudFiles]::DirectoryPolicy($Path, $true)
    for ($parent = [IO.Directory]::GetParent($Path); $null -ne $parent; $parent = $parent.Parent) {
        [CloudFiles]::DirectoryPolicy($parent.FullName, $false)
    }
}

function Read-CloudSource([string] $Path, [string] $Root) {
    Assert-CloudCondition ([IO.Path]::IsPathFullyQualified($Path) -and $Path -notmatch '(^|[\\/])\.\.?([\\/]|$)')
    $absolute = [IO.Path]::GetFullPath($Path)
    $relative = [IO.Path]::GetRelativePath($Root, $absolute)
    Assert-CloudCondition ($relative -match '^\.\.[\\/]' -or [IO.Path]::IsPathFullyQualified($relative))
    Assert-CloudDirectory ([IO.Path]::GetDirectoryName($absolute))
    return [CloudFiles]::Read($absolute, $false)
}

function Write-CloudFile([string] $Path, [string] $Text) {
    $options = [IO.FileStreamOptions]::new()
    $options.Mode = 'CreateNew'
    $options.Access = 'Write'
    $options.Share = 'None'
    if ($IsLinux) { $options.UnixCreateMode = [IO.UnixFileMode]384 }
    $stream = [IO.File]::Open($Path, $options)
    try { $stream.Write([Text.Encoding]::UTF8.GetBytes($Text)) }
    finally { $stream.Dispose() }
}

function Remove-CloudFile([string] $Path) {
    [IO.File]::Delete($Path)
    Assert-CloudCondition (![IO.Path]::Exists($Path))
}

function Initialize-CloudWorkspace([string] $Workspace, [string] $State) {
    Assert-CloudDirectory $Workspace
    Assert-CloudDirectory (Join-Path $Workspace 'src')
    Assert-CloudCondition ([IO.Directory]::GetFileSystemEntries($Workspace).Length -eq 1)
    Write-CloudFile $State ([IO.Path]::GetFullPath($Workspace))
}

function Find-CloudAdc([string] $Workspace, [string] $State, [string] $OutputPath) {
    Assert-CloudDirectory $Workspace
    Assert-CloudDirectory (Join-Path $Workspace 'src')
    Assert-CloudCondition ([CloudFiles]::Read($State, $false) -ceq [IO.Path]::GetFullPath($Workspace))
    $files = @([IO.Directory]::GetFileSystemEntries([IO.Path]::GetFullPath($Workspace)) |
        Where-Object { [IO.Path]::GetFileName($_) -cne 'src' })
    if (!$files.Count) { return }
    Assert-CloudCondition ($files.Count -eq 1 -and [IO.Path]::GetFileName($files[0]) -cmatch '\Agha-creds-[a-z0-9]{16}\.json\z' -and
        (!$OutputPath -or $files[0] -ceq $OutputPath))
    $null = [CloudFiles]::Read($files[0], $true, 0)
    return $files[0]
}

function Get-CloudAdc([string] $Workspace, [string] $State, [string] $OutputPath) {
    Assert-CloudCondition (![string]::IsNullOrWhiteSpace($OutputPath) -and [IO.Path]::IsPathFullyQualified($OutputPath))
    $file = Find-CloudAdc $Workspace $State $OutputPath
    Assert-CloudCondition ($file -ceq $OutputPath)
    $null = [CloudFiles]::Read($file, $false)
    return $file
}

function Remove-CloudAdc([string] $Workspace, [string] $State, [string] $OutputPath, [bool] $ProcessesStopped = $true) {
    Assert-CloudCondition $ProcessesStopped
    $file = Find-CloudAdc $Workspace $State $OutputPath
    if ($file) { Remove-CloudFile $file }
    Assert-CloudCondition ([IO.Directory]::GetFileSystemEntries($Workspace).Length -eq 1)
}


function Read-CloudJson([string] $Text) {
    # Reject duplicate names before conversion (including escaped names and case variants).
    function Read-Value([Text.Json.JsonElement] $Element) {
        switch ($Element.ValueKind) {
            Object {
                $fields = [hashtable]::new([StringComparer]::OrdinalIgnoreCase)
                foreach ($member in $Element.EnumerateObject()) {
                    $fields.Add($member.Name, (Read-Value $member.Value))
                }
                return $fields
            }
            String { return $Element.GetString() }
            True { return $true }
            False { return $false }
            Number { return $Element.GetInt32() }
            default { throw 'Invalid property type' }
        }
    }
    $document = [Text.Json.JsonDocument]::Parse($Text, [Text.Json.JsonDocumentOptions]::new())
    try { return Read-Value $document.RootElement } finally { $document.Dispose() }
}

function Assert-Fields($Object, [string[]] $Required, [string[]] $Optional = @()) {
    Assert-CloudCondition ($Object -is [hashtable])
    foreach ($key in $Object.Keys) { Assert-CloudCondition ($key -cin ($Required + $Optional)) }
    foreach ($key in $Required) { Assert-CloudCondition ($Object.ContainsKey($key)) }
}

function Assert-Text($Value) {
    Assert-CloudCondition ($Value -is [string] -and ![string]::IsNullOrWhiteSpace($Value) -and $Value -notmatch '[\x00-\x1f]')
}

function Assert-LocalAdc($Model) {
    $common = @('token_uri','universe_domain','quota_project_id')
    switch -CaseSensitive ($Model.type) {
        'authorized_user' {
            Assert-Fields $Model @('type','client_id','client_secret','refresh_token') $common
        }
        'service_account' {
            Assert-Fields $Model @('type','project_id','client_email','private_key','private_key_id','client_id') ($common + @(
                'auth_uri','auth_provider_x509_cert_url','client_x509_cert_url'))
            Assert-CloudCondition ($Model.client_email -cmatch '\A[a-z0-9-]+@[a-z0-9-]+\.iam\.gserviceaccount\.com\z')
            if ($Model.ContainsKey('auth_uri')) {
                Assert-CloudCondition ($Model.auth_uri -ceq 'https://accounts.google.com/o/oauth2/auth')
            }
            if ($Model.ContainsKey('auth_provider_x509_cert_url')) {
                Assert-CloudCondition ($Model.auth_provider_x509_cert_url -ceq 'https://www.googleapis.com/oauth2/v1/certs')
            }
            if ($Model.ContainsKey('client_x509_cert_url')) {
                Assert-CloudCondition ($Model.client_x509_cert_url -ceq
                    ('https://www.googleapis.com/robot/v1/metadata/x509/' + [Uri]::EscapeDataString($Model.client_email)))
            }
            Assert-CloudCondition ($Model.private_key -is [string] -and $Model.private_key -cmatch '\A-----BEGIN PRIVATE KEY-----')
            $rsa = [Security.Cryptography.RSA]::Create()
            try { $rsa.ImportFromPem($Model.private_key) } finally { $rsa.Dispose() }
        }
        default { throw 'Unsupported ADC type' }
    }
    foreach ($key in $Model.Keys) { if ($key -cne 'private_key') { Assert-Text $Model[$key] } }
    if ($Model.ContainsKey('token_uri')) {
        Assert-CloudCondition ($Model.token_uri -ceq 'https://oauth2.googleapis.com/token')
    }
    if ($Model.ContainsKey('universe_domain')) { Assert-CloudCondition ($Model.universe_domain -ceq 'googleapis.com') }
}

function Assert-SnowflakeHost([string] $ServerName) {
    Assert-CloudCondition ($ServerName.Length -le 253 -and
        $ServerName -cmatch '\A(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+snowflakecomputing\.com\z' -and
        $ServerName -ine 'my-org-my-account.snowflakecomputing.com')
}

function Assert-SnowflakeConfig($Config, [string] $ServerName) {
    Assert-SnowflakeHost $ServerName
    Assert-Fields $Config @('url','properties') @('poolSize','preInitialize')
    Assert-Text $Config.url
    Assert-CloudCondition ($Config.url -cmatch ('\Ajdbc:snowflake://' + [regex]::Escape($ServerName) + '(?::443)?/?\z'))
    if ($Config.ContainsKey('poolSize')) { Assert-CloudCondition ($Config.poolSize -is [int] -and $Config.poolSize -gt 0) }
    if ($Config.ContainsKey('preInitialize')) { Assert-CloudCondition ($Config.preInitialize -is [bool]) }
    $p = $Config.properties
    $names = @('user','role','warehouse','db','schema')
    Assert-Fields $p ($names + @('authenticator','ssl','ocspFailOpen','private_key_file','private_key_pwd')) @(
        'loginTimeout','JDBC_QUERY_RESULT_FORMAT')
    foreach ($key in $names) {
        Assert-Text $p[$key]
        Assert-CloudCondition ($p[$key] -cmatch '\A[A-Z_][A-Z0-9_$]{0,254}\z')
    }
    Assert-Text $p.private_key_file
    Assert-Text $p.private_key_pwd
    Assert-CloudCondition ($p.authenticator -ceq 'SNOWFLAKE_JWT' -and $p.ssl -is [bool] -and $p.ssl -and
        $p.ocspFailOpen -is [bool] -and !$p.ocspFailOpen)
    if ($p.ContainsKey('loginTimeout')) {
        Assert-CloudCondition ($p.loginTimeout -is [int] -and $p.loginTimeout -ge 1 -and $p.loginTimeout -le 30)
    }
    if ($p.ContainsKey('JDBC_QUERY_RESULT_FORMAT')) {
        Assert-CloudCondition ($p.JDBC_QUERY_RESULT_FORMAT -is [string] -and $p.JDBC_QUERY_RESULT_FORMAT -ceq 'JSON')
    }
}

function Assert-CloudTls([string] $ServerName) {
    Assert-SnowflakeHost $ServerName
    $limit = [Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(30))
    $tcp = [Net.Sockets.TcpClient]::new()
    $ssl = $null
    try {
        $null = $tcp.ConnectAsync($ServerName, 443, $limit.Token).AsTask().GetAwaiter().GetResult()
        $ssl = [Net.Security.SslStream]::new($tcp.GetStream(), $false)
        $options = [Net.Security.SslClientAuthenticationOptions]::new()
        $options.TargetHost = $ServerName
        $null = $ssl.AuthenticateAsClientAsync($options, $limit.Token).GetAwaiter().GetResult()
        Assert-CloudCondition ($ssl.IsAuthenticated -and $ssl.IsEncrypted)
    } catch { throw 'TLS preflight failed' }
    finally {
        try { if ($ssl) { $ssl.Dispose() } }
        finally { $tcp.Dispose(); $limit.Dispose() }
    }
}

function Invoke-CloudJdbc([string] $Provider, [string] $Root, [string] $PrivateDirectory, [switch] $Ci) {
    Assert-CloudDirectory $PrivateDirectory
    $owned = [Collections.Generic.List[string]]::new()
    $child = @{}
    $stopped = $true
    try {
        if ($Provider -ceq 'snowflake') {
            $serverName = $env:SNOWFLAKE_TEST_HOST
            $keyCopy = Join-Path $PrivateDirectory 'account.p8'
            if ($Ci) {
                try {
                    $pem = $env:SNOWFLAKE_IT_KEY_P8
                    $model = @{url="jdbc:snowflake://$serverName/"; properties=@{
                        user=$env:SNOWFLAKE_IT_USER; role=$env:SNOWFLAKE_IT_ROLE; warehouse=$env:SNOWFLAKE_IT_WAREHOUSE
                        db=$env:SNOWFLAKE_IT_DB; schema=$env:SNOWFLAKE_IT_SCHEMA; authenticator='SNOWFLAKE_JWT'
                        ssl=$true; ocspFailOpen=$false; loginTimeout=15; JDBC_QUERY_RESULT_FORMAT='JSON'
                        private_key_file=$keyCopy; private_key_pwd=$env:SNOWFLAKE_IT_KEY_PASSPHRASE
                    }}
                } finally {
                    foreach ($key in 'USER','ROLE','WAREHOUSE','DB','SCHEMA','KEY_P8','KEY_PASSPHRASE') {
                        [Environment]::SetEnvironmentVariable("SNOWFLAKE_IT_$key", $null)
                    }
                    $env:SNOWFLAKE_TEST_HOST = $null
                }
            } else {
                $model = Read-CloudJson (Read-CloudSource $env:APPROOK_IT_SNOWFLAKE_CONFIG $Root)
            }
            Assert-SnowflakeConfig $model $serverName
            $properties = $model.properties
            if (!$Ci) { $pem = Read-CloudSource $properties.private_key_file $Root }
            Assert-CloudCondition ($pem -cmatch '\A-----BEGIN ENCRYPTED PRIVATE KEY-----\r?\n[A-Za-z0-9+/=\r\n]+-----END ENCRYPTED PRIVATE KEY-----\s*\z')
            $rsa = [Security.Cryptography.RSA]::Create()
            try {
                $rsa.ImportFromEncryptedPem($pem, $properties.private_key_pwd)
                Assert-CloudCondition ($rsa.KeySize -ge 2048)
            } finally { $rsa.Dispose() }
            Write-CloudFile $keyCopy $pem
            $owned.Add($keyCopy)
            $properties.private_key_file = $keyCopy
            $properties.JDBC_QUERY_RESULT_FORMAT = 'JSON'
            $copy = Join-Path $PrivateDirectory 'session.json'
            $json = @{url="jdbc:snowflake://$serverName/";properties=$properties} | ConvertTo-Json -Depth 4 -Compress
            Write-CloudFile $copy $json
            $owned.Add($copy)
            $selected = Read-CloudJson ([CloudFiles]::Read($copy, $false))
            Assert-SnowflakeConfig $selected $serverName
            Assert-CloudCondition ($selected.properties.JDBC_QUERY_RESULT_FORMAT -ceq 'JSON')
            Assert-CloudTls $selected.url.Substring('jdbc:snowflake://'.Length).TrimEnd('/')
            Assert-CloudCondition ([CloudFiles]::Read($copy, $false) -ceq $json -and [CloudFiles]::Read($keyCopy, $false) -ceq $pem)
            $child.APPROOK_IT_SNOWFLAKE_CONFIG = $copy
        } elseif ($Provider -ceq 'bigquery') {
            Assert-BigQuerySelection $env:APPROOK_IT_BIGQUERY_PROJECT $env:APPROOK_IT_BIGQUERY_LOCATION
            $child.APPROOK_IT_BIGQUERY_PROJECT = $env:APPROOK_IT_BIGQUERY_PROJECT
            $child.APPROOK_IT_BIGQUERY_LOCATION = $env:APPROOK_IT_BIGQUERY_LOCATION
            if ($Ci) {
                $child.GOOGLE_APPLICATION_CREDENTIALS = Get-CloudAdc $env:GITHUB_WORKSPACE (
                    Join-Path $PrivateDirectory 'workspace') $env:GOOGLE_APPLICATION_CREDENTIALS
            } else {
                $json = Read-CloudSource $env:GOOGLE_APPLICATION_CREDENTIALS $Root
                Assert-LocalAdc (Read-CloudJson $json)
                $copy = Join-Path $PrivateDirectory 'adc.json'
                Write-CloudFile $copy $json
                $owned.Add($copy)
                $child.GOOGLE_APPLICATION_CREDENTIALS = $copy
            }
        } else { throw 'Invalid provider' }
        $stopped = $false
        $code = Invoke-CloudMaven $Provider $child
        $stopped = $true
        return $code
    } catch {
        $stopped = $_.Exception.Data['ProcessesStopped'] -ne $false
        throw
    } finally {
        if ($stopped) { foreach ($path in $owned) { Remove-CloudFile $path } }
    }
}

# Start a suspended child with an explicit handle list. Membership and kill-on-close are
# established at process creation, before the first instruction or any descendant.
if ($IsWindows -and !('CloudJob' -as [type])) {
Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

public static class CloudJob {
    [StructLayout(LayoutKind.Sequential)]
    struct Startup {
        public int size;
        public IntPtr reserved, desktop, title;
        public int x, y, xsize, ysize, xchars, ychars, fill, flags;
        public short show, bytes;
        public IntPtr data, input, output, error, attributes;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct Child {
        public IntPtr process, thread;
        public uint id, threadId;
    }
    [StructLayout(LayoutKind.Explicit, Size=144)]
    struct Limits { [FieldOffset(16)] public uint flags; }
    [StructLayout(LayoutKind.Explicit, Size=48)]
    struct Accounting { [FieldOffset(40)] public uint active; }

    const string Kernel = "kernel32.dll";
    [DllImport(Kernel, SetLastError=true)] static extern IntPtr CreateJobObject(IntPtr attributes, IntPtr name);
    [DllImport(Kernel, SetLastError=true)] static extern bool SetInformationJobObject(IntPtr job, int kind, ref Limits data, int size);
    [DllImport(Kernel, SetLastError=true)] static extern bool QueryInformationJobObject(IntPtr job, int kind, out Accounting data, int size, IntPtr returned);
    [DllImport(Kernel, SetLastError=true)] static extern bool TerminateJobObject(IntPtr job, int code);
    [DllImport(Kernel, SetLastError=true)] static extern bool InitializeProcThreadAttributeList(IntPtr list, int count, int flags, ref IntPtr size);
    [DllImport(Kernel, SetLastError=true)] static extern bool UpdateProcThreadAttribute(IntPtr list, int flags, IntPtr key, IntPtr data, IntPtr size, IntPtr previous, IntPtr returned);
    [DllImport(Kernel)] static extern void DeleteProcThreadAttributeList(IntPtr list);
    [DllImport(Kernel, SetLastError=true, CharSet=CharSet.Unicode)] static extern bool CreateProcess(string file,
        StringBuilder command, IntPtr process, IntPtr thread, bool inherit, uint flags, string environment,
        string workingDirectory, ref Startup info, out Child child);
    [DllImport(Kernel, SetLastError=true)] static extern uint ResumeThread(IntPtr thread);
    [DllImport(Kernel, SetLastError=true)] static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);
    [DllImport(Kernel, SetLastError=true)] static extern bool GetExitCodeProcess(IntPtr handle, out int code);
    [DllImport(Kernel)] static extern bool CloseHandle(IntPtr handle);

    static void Check(bool ok) { if (!ok) throw new Win32Exception(); }
    static int Size(IntPtr job) {
        Check(QueryInformationJobObject(job, 1, out var counts, Marshal.SizeOf<Accounting>(), IntPtr.Zero));
        return (int)counts.active;
    }
    static string Quote(string value) {
        if (value.Contains('\0')) throw new ArgumentException();
        return "\"" + Regex.Replace(value, @"(\\*)(""|$)", m => {
            string slashes = m.Groups[1].Value;
            return slashes + slashes + (m.Groups[2].Length == 0 ? "" : "\\\"");
        }) + "\"";
    }
    static void Stop(IntPtr job, Child child) {
        if (Size(job) == 0) return;
        // Request an orderly exit when there is a window. Console-only children may ignore it.
        if (WaitForSingleObject(child.process, 0) == 258) {
            try {
                using var root = Process.GetProcessById((int)child.id);
                root.CloseMainWindow();
            } catch (ArgumentException) { }
        }
        var clock = Stopwatch.StartNew();
        while (Size(job) > 0 && clock.ElapsedMilliseconds < 300) Thread.Sleep(10);
        if (Size(job) > 0) Check(TerminateJobObject(job, 1));
        clock.Restart();
        while (Size(job) > 0 && clock.ElapsedMilliseconds < 5000) Thread.Sleep(10);
        Check(Size(job) == 0);
    }

    public static int Run(ProcessStartInfo start, string log, TimeSpan timeout, CancellationToken token) {
        if (IntPtr.Size != 8 || !Path.IsPathFullyQualified(start.FileName) || start.Arguments.Length != 0)
            throw new ArgumentException();
        var command = new StringBuilder(Quote(start.FileName));
        foreach (var arg in start.ArgumentList) command.Append(' ').Append(Quote(arg));
        var env = string.Concat(start.Environment.OrderBy(x => x.Key, StringComparer.OrdinalIgnoreCase)
            .Select(x => x.Key + "=" + x.Value + "\0")) + "\0";
        using var output = new FileStream(log, FileMode.CreateNew, FileAccess.Write, FileShare.Inheritable);
        using var input = new FileStream("NUL", FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Inheritable);
        var job = CreateJobObject(IntPtr.Zero, IntPtr.Zero);
        Check(job != IntPtr.Zero);
        var child = new Child();
        // Reuse the caller's console. A separate hidden console host can outlive the process.
        // Keep all three streams redirected and hide any window if no console is available.
        const int useStdHandles = 0x100, useShowWindow = 0x1;
        var info = new Startup {
            size = Marshal.SizeOf<Startup>(), flags = useStdHandles | useShowWindow, show = 0,
            input = input.SafeFileHandle.DangerousGetHandle(),
            output = output.SafeFileHandle.DangerousGetHandle(), error = output.SafeFileHandle.DangerousGetHandle()
        };
        IntPtr attributes = IntPtr.Zero, entries = IntPtr.Zero, bytes = IntPtr.Zero;
        bool initialized = false, started = false, stopped = true;
        try {
            var limits = new Limits { flags = 0x2000 }; // KILL_ON_JOB_CLOSE, no breakaway
            Check(SetInformationJobObject(job, 9, ref limits, Marshal.SizeOf<Limits>()));
            InitializeProcThreadAttributeList(IntPtr.Zero, 2, 0, ref bytes);
            attributes = Marshal.AllocHGlobal(bytes);
            Check(InitializeProcThreadAttributeList(attributes, 2, 0, ref bytes));
            initialized = true;
            info.attributes = attributes;
            entries = Marshal.AllocHGlobal(3 * IntPtr.Size);
            Marshal.WriteIntPtr(entries, job);
            Marshal.WriteIntPtr(entries, IntPtr.Size, info.input);
            Marshal.WriteIntPtr(entries, 2 * IntPtr.Size, info.output);
            Check(UpdateProcThreadAttribute(attributes, 0, (IntPtr)0x2000D, entries, (IntPtr)IntPtr.Size, IntPtr.Zero, IntPtr.Zero));
            Check(UpdateProcThreadAttribute(attributes, 0, (IntPtr)0x20002, entries + IntPtr.Size, (IntPtr)(2 * IntPtr.Size), IntPtr.Zero, IntPtr.Zero));
            token.ThrowIfCancellationRequested();
            var clock = Stopwatch.StartNew();
            const uint suspended = 0x4, unicodeEnvironment = 0x400, extendedStartup = 0x80000;
            Check(CreateProcess(start.FileName, command, IntPtr.Zero, IntPtr.Zero, true,
                suspended | unicodeEnvironment | extendedStartup,
                env, start.WorkingDirectory, ref info, out child));
            started = true;
            stopped = false;
            Check(Size(job) == 1 && ResumeThread(child.thread) == 1);
            for (;;) {
                uint status = WaitForSingleObject(child.process, 25);
                token.ThrowIfCancellationRequested();
                if (clock.Elapsed >= timeout) throw new TimeoutException();
                if (status == 0) break;
                Check(status == 258);
            }
            if (Size(job) != 0) throw new InvalidOperationException("Live descendant");
            stopped = true;
            Check(GetExitCodeProcess(child.process, out int code));
            return code;
        } finally {
            try {
                if (started && !stopped) {
                    try { Stop(job, child); }
                    catch {
                        var error = new InvalidOperationException("Cannot verify job termination");
                        error.Data["ProcessesStopped"] = false;
                        throw error;
                    }
                }
            } finally {
                if (started) { CloseHandle(child.thread); CloseHandle(child.process); }
                CloseHandle(job);
                if (initialized) DeleteProcThreadAttributeList(attributes);
                Marshal.FreeHGlobal(attributes);
                Marshal.FreeHGlobal(entries);
            }
        }
    }
}
'@
}


function Invoke-LinuxCloudProcess($StartInfo, $Log, $Timeout, $CancellationToken) {
    # A dedicated subreaper owns adopted children even if a writer changes process group
    # or starts a new session. Only this pipe carries the child's private environment.
    $program = @'
import ctypes, json, os, select, signal, subprocess, sys, time

os.umask(0o077)
libc = ctypes.CDLL(None, use_errno=True)
active = ctypes.c_int()
if libc.prctl(36, 1, 0, 0, 0) or libc.prctl(37, ctypes.byref(active), 0, 0, 0) or not active.value:
    sys.exit(2)
if not hasattr(os, 'pidfd_open') or not hasattr(signal, 'pidfd_send_signal'):
    sys.exit(2)
config = json.loads(sys.stdin.buffer.readline())
owner = os.getpid()
children = f'/proc/{owner}/task/{owner}/children'

def stat(pid):
    with open(f'/proc/{pid}/stat') as source:
        fields = source.read().rsplit(')', 1)[1].split()
    return int(fields[1]), int(fields[19])

def request(sig):
    with open(children) as source:
        ids = [int(x) for x in source.read().split()]
    for pid in ids:
        try:
            parent, birth = stat(pid)
            fd = os.pidfd_open(pid)
            try:
                if parent != owner or stat(pid) != (owner, birth):
                    raise RuntimeError('uncertain process identity')
                signal.pidfd_send_signal(fd, sig)
            finally:
                os.close(fd)
        except (FileNotFoundError, ProcessLookupError):
            pass

def empty():
    while True:
        try:
            pid, status = os.waitpid(-1, os.WNOHANG)
            if pid == 0:
                return False
        except ChildProcessError:
            return True

def drain(sig, seconds):
    until = time.monotonic() + seconds
    while not empty():
        request(sig)
        if time.monotonic() >= until:
            return False
        time.sleep(.01)
    return True

with open(config['log'], 'xb') as log:
    end = time.monotonic() + config['timeout']
    root = subprocess.Popen(config['args'], cwd=config['cwd'], env=config['env'],
                            stdin=subprocess.DEVNULL, stdout=log, stderr=log, start_new_session=True)
    result = None
    try:
        while not select.select([sys.stdin], [], [], .025)[0] and time.monotonic() < end:
            if root.poll() is not None:
                if empty():
                    result = root.returncode
                break
    finally:
        if not drain(signal.SIGTERM, .3) and not drain(signal.SIGKILL, 5):
            sys.exit(3)
        if not empty():
            sys.exit(3)
    print('stopped', result if result is not None else 'aborted')
'@
    $info = [Diagnostics.ProcessStartInfo]::new('/usr/bin/python3')
    $info.UseShellExecute = $false
    $info.Environment.Clear()
    $info.RedirectStandardInput = $info.RedirectStandardOutput = $info.RedirectStandardError = $true
    foreach ($arg in '-I','-S','-c',$program) { $info.ArgumentList.Add($arg) }
    $request = @{log=$Log; cwd=$StartInfo.WorkingDirectory; args=@($StartInfo.FileName) + @($StartInfo.ArgumentList)
        env=$StartInfo.Environment; timeout=$Timeout.TotalSeconds} | ConvertTo-Json -Compress -Depth 4
    $process = [Diagnostics.Process]::Start($info)
    $confirmed = $false
    try {
        $process.StandardInput.WriteLine($request)
        $process.StandardInput.Flush()
        $watch = [Diagnostics.Stopwatch]::StartNew()
        while (!$process.WaitForExit(40)) {
            if ($CancellationToken.IsCancellationRequested -or $watch.Elapsed -ge $Timeout) {
                $process.StandardInput.Close()
                $null = $process.WaitForExit(16000)
                break
            }
        }
        Assert-CloudCondition ($process.HasExited -and $process.ExitCode -eq 0)
        $answer = $process.StandardOutput.ReadToEnd().Trim()
        Assert-CloudCondition ($answer -cmatch '\Astopped (aborted|-?[0-9]+)\z')
        $confirmed = $true
        Assert-CloudCondition ($Matches[1] -ne 'aborted' -and !$CancellationToken.IsCancellationRequested -and
            $watch.Elapsed -lt $Timeout)
        return [int]$Matches[1]
    } finally {
        $process.Dispose()
        if (!$confirmed) {
            $failure = [InvalidOperationException]::new('Missing supervisor termination evidence')
            $failure.Data['ProcessesStopped'] = $false
            throw $failure
        }
    }
}

function Invoke-CloudProcess($StartInfo, [TimeSpan] $Timeout, [Threading.CancellationToken] $CancellationToken) {
    $log = Join-Path $StartInfo.Environment['TEMP'] ("child-" + [guid]::NewGuid().ToString('N') + '.log')
    if ($IsLinux) { return Invoke-LinuxCloudProcess $StartInfo $log $Timeout $CancellationToken }
    Assert-CloudCondition $IsWindows
    try { return [CloudJob]::Run($StartInfo, $log, $Timeout, $CancellationToken) }
    catch {
        if ($_.Exception.InnerException -and $_.Exception.InnerException.Data['ProcessesStopped'] -eq $false) {
            $_.Exception.Data['ProcessesStopped'] = $false
        }
        throw
    }
}

function Invoke-CloudGit([string] $Directory, [string[]] $Arguments) {
    $git = (Get-Command git -CommandType Application | Select-Object -First 1).Source
    $info = [Diagnostics.ProcessStartInfo]::new($git)
    $info.WorkingDirectory = $Directory
    $info.UseShellExecute = $false
    $info.Environment.Clear()
    if ($IsWindows) { $info.Environment['SystemRoot'] = $env:SystemRoot }
    $info.Environment['GIT_CONFIG_NOSYSTEM'] = '1'
    $info.Environment['GIT_CONFIG_GLOBAL'] = if ($IsWindows) { 'NUL' } else { '/dev/null' }
    $info.Environment['GIT_NO_REPLACE_OBJECTS'] = '1'
    $info.RedirectStandardOutput = $info.RedirectStandardError = $true
    $gitOptions = @('--no-optional-locks','-c','core.fsmonitor=false')
    if ($IsWindows) { $gitOptions += '-c','core.autocrlf=true' }
    foreach ($arg in $gitOptions + $Arguments) { $info.ArgumentList.Add($arg) }
    $proc = [Diagnostics.Process]::Start($info)
    try {
        $output = $proc.StandardOutput.ReadToEndAsync()
        $errors = $proc.StandardError.ReadToEndAsync()
        if (!$proc.WaitForExit(30000)) { $proc.Kill($true); throw 'Source validation timed out' }
        Assert-CloudCondition ($proc.ExitCode -eq 0 -and !$errors.GetAwaiter().GetResult())
        return $output.GetAwaiter().GetResult().TrimEnd()
    } finally { $proc.Dispose() }
}

function Assert-CloudSource([string] $Root, [string] $ExpectedSha, [switch] $Initial) {
    Assert-CloudDirectory $Root
    $top = Invoke-CloudGit $Root @('rev-parse','--show-toplevel')
    Assert-CloudCondition ([IO.Path]::GetFullPath($top) -ceq $Root)
    $origin = Invoke-CloudGit $Root @('remote','get-url','--all','origin')
    Assert-CloudCondition ($origin -ceq 'https://github.com/approok/AppRook.git' -or
        ($env:GITHUB_ACTIONS -ceq 'true' -and $origin -ceq 'https://github.com/approok/AppRook'))
    Assert-CloudCondition ((Invoke-CloudGit $Root @('rev-parse','--verify','HEAD^{commit}')) -ceq $ExpectedSha)
    if ($Initial) {
        Assert-CloudCondition (!(Invoke-CloudGit $Root @('status','--porcelain=v1','--ignored','--untracked-files=all')))
    } else {
        $null = Invoke-CloudGit $Root @('diff','--no-ext-diff','--no-textconv','--exit-code','HEAD','--')
        $null = Invoke-CloudGit $Root @('diff','--cached','--exit-code','HEAD','--')
    }
    foreach ($file in '.mvn/extensions.xml','.mvn/maven.config','.mvn/jvm.config') {
        Assert-CloudCondition (![IO.Path]::Exists((Join-Path $Root $file)))
    }
}

function Get-CloudFingerprint([string[]] $Directories) {
    $hash = [Security.Cryptography.IncrementalHash]::CreateHash([Security.Cryptography.HashAlgorithmName]::SHA256)
    try {
        foreach ($base in $Directories) {
            if (![IO.Directory]::Exists($base)) { continue }
            $pendingDirs = [Collections.Generic.Stack[string]]::new()
            $pendingDirs.Push($base)
            while ($pendingDirs.Count) {
                $directory = $pendingDirs.Pop()
                $entries = [IO.Directory]::GetFileSystemEntries($directory)
                [array]::Sort($entries, [StringComparer]::Ordinal)
                foreach ($item in $entries) {
                    $attrs = [IO.File]::GetAttributes($item)
                    Assert-CloudCondition (!($attrs -band [IO.FileAttributes]::ReparsePoint))
                    if ($item -ceq (Join-Path $base '.git')) { continue }
                    $hash.AppendData([Text.Encoding]::UTF8.GetBytes($item + [char]0))
                    if ($attrs -band [IO.FileAttributes]::Directory) { $pendingDirs.Push($item); continue }
                    $stream = [IO.File]::OpenRead($item)
                    try { $hash.AppendData([Security.Cryptography.SHA256]::HashData($stream)) }
                    finally { $stream.Dispose() }
                }
            }
        }
        return [Convert]::ToHexString($hash.GetHashAndReset())
    } finally { $hash.Dispose() }
}

function Assert-CloudReportsPath([string] $Root) {
    $current = $Root
    foreach ($part in 'providers','provider','target','surefire-reports') {
        $current = Join-Path $current $part
        if (![IO.Path]::Exists($current)) { break }
        [CloudFiles]::DirectoryPolicy($current, $true)
    }
}

function Get-CloudTools {
    $jdk = [IO.Path]::GetFullPath($env:JAVA_HOME)
    $javaBin = if ($IsWindows) { 'java.exe' } else { 'java' }
    $binary = Join-Path $jdk "bin/$javaBin"
    Assert-CloudCondition ([IO.File]::Exists($binary) -and
        [IO.File]::ReadAllText((Join-Path $jdk 'release')) -cmatch '(?m)^JAVA_VERSION="21(?:\.|")')
    $mavenHome = if ($env:MAVEN_HOME) { $env:MAVEN_HOME } else {
        $launcher = (Get-Command mvn -CommandType Application | Select-Object -First 1).Source
        [IO.Directory]::GetParent([IO.Path]::GetDirectoryName($launcher)).FullName
    }
    Assert-CloudCondition ([IO.Path]::IsPathFullyQualified($mavenHome) -and
        [IO.File]::Exists((Join-Path $mavenHome 'lib/maven-core-3.10.0.jar')))
    Assert-CloudCondition (@([IO.Directory]::GetFiles((Join-Path $mavenHome 'lib/ext'), '*.jar', 'AllDirectories')).Count -eq 0)
    $boot = [IO.Directory]::GetFiles((Join-Path $mavenHome 'boot'), 'plexus-classworlds-*.jar')
    Assert-CloudCondition ($boot.Length -eq 1)
    return @{ java=$binary; jdk=$jdk; maven=$mavenHome; boot=$boot[0] }
}

function Invoke-CloudMaven($Provider, $Environment, [switch] $Prepare) {
    if (!$Prepare) { Assert-PreparedSource }
    $tools = Get-CloudTools
    $root = $cloudRun.root
    $private = $cloudRun.private
    $info = [Diagnostics.ProcessStartInfo]::new($tools.java)
    $info.WorkingDirectory = $root
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.Environment.Clear()
    $vars = $info.Environment
    $vars['JAVA_HOME'] = $tools.jdk
    $vars['MAVEN_HOME'] = $tools.maven
    $vars['HOME'] = $vars['TEMP'] = $vars['TMP'] = $vars['TMPDIR'] = $private
    $vars['PATH'] = Join-Path $tools.jdk 'bin'
    if ($IsWindows) {
        $vars['SystemRoot'] = $vars['WINDIR'] = $env:SystemRoot
        $vars['USERPROFILE'] = $private
        $vars['ComSpec'] = Join-Path $env:SystemRoot 'System32/cmd.exe'
        $vars['PATH'] += [IO.Path]::PathSeparator + (Join-Path $env:SystemRoot 'System32')
    } else { $vars['PATH'] += ':/usr/bin:/bin' }
    foreach ($key in $Environment.Keys) { $vars.Add($key, $Environment[$key]) }
    $settings = Join-Path $private 'settings.xml'
    if ($Prepare) { Write-CloudFile $settings '<settings/>' }
    Assert-CloudCondition ([CloudFiles]::Read($settings, $false) -ceq '<settings/>')
    # Use the distribution launcher directly. No shell rc, extra JVM options or user settings.
    $arguments = @(
        "-Duser.home=$private", "-Djava.io.tmpdir=$private", '-classpath', $tools.boot,
        "-Dclassworlds.conf=$($tools.maven)/bin/m2.conf", "-Dmaven.home=$($tools.maven)",
        "-Dmaven.multiModuleProjectDirectory=$root", 'org.codehaus.plexus.classworlds.launcher.Launcher',
        '-B','-ntp','-s',$settings,'-gs',$settings,"-Dmaven.repo.local=$private/repository",
        '-pl','providers/provider','-am','-Dsurefire.failIfNoSpecifiedTests=false',
        "-DargLine=-Duser.home=""$private"" -Djava.io.tmpdir=""$private"""
    )
    if ($Prepare) {
        $arguments += '-Dtest=BigQueryProviderTest,SnowflakeProviderTest,CloudPoolCloseTest','clean','test'
    } else {
        $arguments += '-o', "-Dtest=$($cloudRun.label)ProviderIT", 'test'
    }
    foreach ($arg in $arguments) { $info.ArgumentList.Add($arg) }
    $minutes = if ($Prepare) { 7 } else { 10 }
    return Invoke-CloudProcess $info ([TimeSpan]::FromMinutes($minutes)) ([Threading.CancellationToken]::None)
}

function Invoke-CloudPreparation {
    Assert-CloudCondition ((Invoke-CloudMaven $cloudRun.provider @{} -Prepare) -eq 0)
    foreach ($name in 'BigQueryProviderTest','SnowflakeProviderTest','CloudPoolCloseTest') {
        $path = Join-Path $cloudRun.reports "TEST-com.approok.provider.$name.xml"
        Assert-CloudCondition ([IO.File]::Exists($path))
    }
}

function Get-PreparedFingerprint {
    $roots = @($cloudRun.root, (Join-Path $cloudRun.private 'repository'))
    if ([IO.File]::Exists((Join-Path $cloudRun.private 'settings.xml'))) {
        $tools = Get-CloudTools
        $roots += $tools.maven
        $roots += Join-Path $tools.jdk 'bin'
    }
    return Get-CloudFingerprint $roots
}

function Assert-PreparedSource {
    Assert-CloudSource $cloudRun.root $cloudRun.sha
    Assert-CloudReportsPath $cloudRun.root
    $manifest = [CloudFiles]::Read((Join-Path $cloudRun.private 'prepared'), $false)
    Assert-CloudCondition ($manifest -ceq ($cloudRun.identity + (Get-PreparedFingerprint)))
}


function Remove-CloudOutputs {
    # Only report directories owned by this run. Never correct permissions or follow a link.
    $parents = [Collections.Generic.Stack[string]]::new()
    $parents.Push($cloudRun.root)
    while ($parents.Count) {
        $parent = $parents.Pop()
        foreach ($dir in [IO.Directory]::GetDirectories($parent)) {
            if ([IO.Path]::GetFileName($dir) -ceq '.git') { continue }
            Assert-CloudCondition (!([IO.File]::GetAttributes($dir) -band [IO.FileAttributes]::ReparsePoint))
            if ([IO.Path]::GetFileName($parent) -ceq 'target' -and
                    [IO.Path]::GetFileName($dir) -cin 'surefire-reports','surefire') {
                [CloudFiles]::DirectoryPolicy($dir, $true)
                $null = Get-CloudFingerprint @($dir)
                [IO.Directory]::Delete($dir, $true)
            } else { $parents.Push($dir) }
        }
    }
}

function Invoke-CloudProvider([string] $Provider, [string] $Java, [string] $ExpectedSha,
        [string] $Root, [string] $Phase = 'Local') {
    Assert-CloudCondition ($Provider -cin 'bigquery','snowflake' -and $Java -ceq '21' -and
        $ExpectedSha -cmatch '\A[a-f0-9]{40}\z' -and $Phase -cin 'Local','Prepare','Identity','Live','Cleanup')
    $Root = [IO.Path]::GetFullPath($Root)
    $gitDir = Join-Path $Root '.git'
    Assert-CloudDirectory $Root
    Assert-CloudDirectory $gitDir
    $private = Join-Path $gitDir 'cloud-session'
    $marker = Join-Path $gitDir 'cloud-running'
    $options = [IO.FileStreamOptions]::new()
    $options.Mode = 'CreateNew'
    $options.Access = 'ReadWrite'
    $options.Share = 'None'
    $options.Options = 'DeleteOnClose'
    $lock = [IO.File]::Open((Join-Path $gitDir 'cloud.lock'), $options)
    $held = $false
    $stopped = $true
    $started = $false
    $prepared = $false
    $identity = "$Provider|$ExpectedSha|$Java|"
    $ci = $Phase -cne 'Local'
    $state = Join-Path $private 'workspace'
    $label = if ($Provider -ceq 'bigquery') { 'BigQuery' } else { 'Snowflake' }
    $reports = Join-Path $Root 'providers/provider/target/surefire-reports'
    $report = Join-Path $reports "TEST-com.approok.provider.$($label)ProviderIT.xml"
    $cloudRun = @{ root=$Root; sha=$ExpectedSha; identity=$identity; private=$private; reports=$reports
        label=$label; provider=$Provider }
    try {
        Assert-CloudCondition (![IO.Path]::Exists($marker))
        if ($ci) {
            $context = Get-CloudContext
            Assert-CloudContext $context
            Assert-CloudCondition ($context.provider -ceq $Provider -and $context.sha -ceq $ExpectedSha -and
                (Join-Path $env:GITHUB_WORKSPACE 'src') -ceq $Root)
            $cloudRun.identity += "$($context.run_id)|$($context.run_attempt)|"
        }
        if ($Phase -cin 'Local','Prepare') {
            Assert-CloudCondition (![IO.Path]::Exists($private))
            Assert-CloudSource $Root $ExpectedSha -Initial
            $null = Get-CloudFingerprint @($Root)
        } elseif ($Phase -ceq 'Cleanup' -and ![IO.Path]::Exists($private)) {
            Assert-CloudCondition ([IO.Directory]::GetFileSystemEntries($env:GITHUB_WORKSPACE).Length -eq 1)
            return
        } else {
            Assert-CloudDirectory $private
            Assert-CloudCondition ([CloudFiles]::Read((Join-Path $private 'owner'), $false) -ceq $cloudRun.identity)
        }
        Write-CloudFile $marker $cloudRun.identity
        $held = $true
        if ($Phase -cin 'Local','Prepare') {
            if ($IsLinux) { $null = [IO.Directory]::CreateDirectory($private, [IO.UnixFileMode]448) }
            else { $null = [IO.Directory]::CreateDirectory($private) }
            Assert-CloudDirectory $private
            Write-CloudFile (Join-Path $private 'owner') $cloudRun.identity
            $started = $true
            $stopped = $false
            Invoke-CloudPreparation
            $stopped = $true
            Assert-CloudSource $Root $ExpectedSha
            Assert-CloudReportsPath $Root
            if ([IO.File]::Exists($report)) { Remove-CloudFile $report }
            Write-CloudFile (Join-Path $private 'prepared') ($cloudRun.identity + (Get-PreparedFingerprint))
            $prepared = $true
            if ($Phase -ceq 'Prepare') { return }
        }
        if ($Phase -ceq 'Cleanup') { $started = $true; return }
        Assert-PreparedSource
        Assert-CloudCondition (![IO.Path]::Exists($report))
        if ($Phase -ceq 'Identity') {
            Assert-CloudCondition ($Provider -ceq 'bigquery')
            $inputs = @{ GCP_PROJECT_ID=$env:GCP_PROJECT_ID; BIGQUERY_LOCATION=$env:BIGQUERY_LOCATION
                GCP_WORKLOAD_IDENTITY_PROVIDER=$env:GCP_WORKLOAD_IDENTITY_PROVIDER; GCP_SERVICE_ACCOUNT=$env:GCP_SERVICE_ACCOUNT }
            Assert-GoogleInputs $inputs
            Initialize-CloudWorkspace $env:GITHUB_WORKSPACE $state
            Write-GoogleMasks $inputs
            return
        }
        $started = $true
        $stopped = $false
        $exitCode = Invoke-CloudJdbc $Provider $Root $private -Ci:$ci
        $stopped = $true
        Assert-CloudCondition ($exitCode -is [int])
        Assert-CloudReportsPath $Root
        Assert-CloudCondition (!([IO.File]::GetAttributes($report) -band [IO.FileAttributes]::ReparsePoint))
        Assert-CloudReport $report $Provider 21 $exitCode
    } catch {
        $stopped = $_.Exception.Data['ProcessesStopped'] -ne $false
        throw
    } finally {
        try {
            if ($held -and $stopped) {
                if ($started -and !($Phase -ceq 'Prepare' -and $prepared)) {
                    if ($ci -and $Provider -ceq 'bigquery' -and [IO.File]::Exists($state)) {
                        Remove-CloudAdc $env:GITHUB_WORKSPACE $state $env:GOOGLE_APPLICATION_CREDENTIALS
                    }
                    if ($prepared -or $Phase -cin 'Live','Cleanup') { Remove-CloudOutputs }
                    Assert-CloudDirectory $private
                    $null = Get-CloudFingerprint @($private)
                    [IO.Directory]::Delete($private, $true)
                    Assert-CloudCondition (![IO.Path]::Exists($private))
                }
                Remove-CloudFile $marker
            }
        } finally { $lock.Dispose() }
    }
    $driver = if ($Provider -ceq 'bigquery') { '1.10.0' } else { '4.4.1' }
    $summary = "$label $ExpectedSha Java 21 JDBC $driver lazy=1 prefilled=1 passed=2/2"
    if ($ci) {
        $result = "result_21=$($context.run_id)|1|$Provider|$ExpectedSha|21|2/2"
        [IO.File]::AppendAllText($env:GITHUB_OUTPUT, $result + [Environment]::NewLine)
        [IO.File]::AppendAllText($env:GITHUB_STEP_SUMMARY, $summary + [Environment]::NewLine)
    }
    Write-Output $summary
}

if ($MyInvocation.InvocationName -ne '.') {
    try {
        if ($IsLinux) { $null = [CloudFiles]::umask(63) }
        Assert-CloudCondition ($IsWindows -or $IsLinux)
        Assert-CloudCondition (!$env:RUNNER_DEBUG -and !$env:ACTIONS_STEP_DEBUG -and !$env:ACTIONS_RUNNER_DEBUG)
        switch -CaseSensitive ($Stage) {
            'Preflight' { Invoke-CloudPreflight }
            'Results' {
                $jobs = $env:JOB_RESULTS | ConvertFrom-Json -AsHashtable
                $pre = $jobs.preflight.outputs
                $pre.result = $jobs.preflight.result
                Assert-CloudResults (Get-CloudContext) $pre $jobs
            }
            default {
                $root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
                Invoke-CloudProvider $Provider $Java $ExpectedSha $root $Stage
            }
        }
    } catch {
        [Console]::Error.WriteLine('Cloud provider check failed. No verified result.')
        exit 1
    }
}
