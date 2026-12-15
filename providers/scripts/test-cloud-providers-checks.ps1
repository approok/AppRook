#Requires -Version 7.5
# Offline checks. Supply a previously verified copy of the pinned Google action.
[CmdletBinding()]
param([Parameter(Mandatory)][string] $AuthDirectory)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$runner = Join-Path $PSScriptRoot 'test-cloud-providers.ps1'
$workflow = Join-Path $PSScriptRoot '../../.github/workflows/live-cloud-providers.yml'
$sha = 'a' * 40
$google = @{
    GCP_PROJECT_ID = 'fixture-project'
    BIGQUERY_LOCATION = 'EU'
    GCP_WORKLOAD_IDENTITY_PROVIDER = 'projects/123456789012/locations/global/workloadIdentityPools/fixture-pool/providers/fixture-provider'
    GCP_SERVICE_ACCOUNT = 'fixture-user@fixture-project.iam.gserviceaccount.com'
}
$server = 'fixture-tenant.snowflakecomputing.com'
$passphrase = 'only-for-fixture-%26!'
$script:checks = 0

function Confirm-Check([bool] $Condition, [string] $Case) {
    if (!$Condition) { throw "Failed check $Case" }
    $script:checks++
}

function Confirm-Rejected([string] $Case, [scriptblock] $Operation) {
    try { $null = & $Operation }
    catch {
        if ($_.Exception -is [Management.Automation.CommandNotFoundException] -or
            $_.Exception -is [Management.Automation.ParameterBindingException] -or
            $_.Exception.Message.StartsWith('Failed check ')) { throw }
        $script:checks++
        return
    }
    throw "Unexpected success for $Case"
}

function New-PrivateDirectory([string] $Path) {
    if ($IsWindows) {
        $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User
        $acl = [Security.AccessControl.DirectorySecurity]::new()
        $acl.SetOwner($sid)
        $acl.SetAccessRuleProtection($true, $false)
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
            $sid, 'FullControl', 'ContainerInherit, ObjectInherit', 'None', 'Allow'))
        [IO.FileSystemAclExtensions]::Create([IO.DirectoryInfo]::new($Path), $acl)
    } else {
        $null = [IO.Directory]::CreateDirectory($Path, [IO.UnixFileMode]448)
    }
    return $Path
}

function Write-Fixture([string] $Path, [string] $Value) {
    [IO.File]::WriteAllText($Path, $Value)
    if (!$IsWindows) { [IO.File]::SetUnixFileMode($Path, [IO.UnixFileMode]384) }
}

function New-Child([string] $File, [string[]] $Arguments, [string] $Directory) {
    $info = [Diagnostics.ProcessStartInfo]::new($File)
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.WorkingDirectory = $Directory
    $info.Environment.Clear()
    foreach ($key in 'SystemRoot','WINDIR','PATH','PATHEXT') {
        if (Test-Path "Env:$key") { $info.Environment[$key] = [Environment]::GetEnvironmentVariable($key) }
    }
    $info.Environment['TEMP'] = $Directory
    $info.Environment['TMP'] = $Directory
    $info.Environment['HOME'] = $Directory
    foreach ($item in $Arguments) { $info.ArgumentList.Add($item) }
    return $info
}

function Assert-PrivateLog([string] $Text, [string[]] $Secrets) {
    foreach ($value in $Secrets) {
        foreach ($form in $value, [Uri]::EscapeDataString($value),
                [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($value))) {
            if ($Text.Contains($form)) { throw 'Unmasked fixture data' }
        }
    }
}

function Read-VisibleLog([string] $Log) {
    $masks = [Collections.Generic.List[string]]::new()
    foreach ($line in $Log -split '\r?\n') {
        if ($line -cmatch '^::add-mask::(.+)$') {
            $masks.Add($Matches[1].Replace('%0A', "`n").Replace('%0D', "`r").Replace('%25', '%'))
            continue
        }
        $visible = $line.Replace('%0A', "`n").Replace('%0D', "`r").Replace('%25', '%')
        foreach ($mask in ($masks | Sort-Object Length -Descending)) { $visible = $visible.Replace($mask, '***') }
        $visible
    }
}

function Invoke-AuthEntry([string] $Entry, [string] $Directory, [bool] $Success) {
    $info = New-Child (Get-Command node -CommandType Application | Select-Object -First 1).Source @(
        '--require', "$scratch/transport.cjs", (Join-Path $AuthDirectory "dist/$Entry/index.js")
    ) $Directory
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $inputs = @{
        INPUT_PROJECT_ID = $google.GCP_PROJECT_ID
        INPUT_WORKLOAD_IDENTITY_PROVIDER = $google.GCP_WORKLOAD_IDENTITY_PROVIDER
        INPUT_SERVICE_ACCOUNT = $google.GCP_SERVICE_ACCOUNT
        INPUT_CREATE_CREDENTIALS_FILE = 'true'
        INPUT_EXPORT_ENVIRONMENT_VARIABLES = 'false'
        INPUT_CLEANUP_CREDENTIALS = 'true'
        INPUT_UNIVERSE = 'googleapis.com'
        ACTIONS_ID_TOKEN_REQUEST_TOKEN = 'fixture-request-token'
        ACTIONS_ID_TOKEN_REQUEST_URL = 'https://tokens.invalid/id?fixture=1'
        GITHUB_WORKSPACE = "$Directory/work"
        GITHUB_OUTPUT = "$Directory/outputs"
        GITHUB_ENV = "$Directory/env"
        FIXTURE_SUCCESS = "$Success"
        FIXTURE_ENTRY = $Entry
    }
    foreach ($key in $inputs.Keys) { $info.Environment[$key] = $inputs[$key] }
    $process = [Diagnostics.Process]::Start($info)
    try {
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (!$process.WaitForExit(15000)) { $process.Kill($true); throw 'Action timed out' }
        $expected = if ($Entry -eq 'main' -and !$Success) { 1 } else { 0 }
        Confirm-Check ($process.ExitCode -eq $expected) "auth $Entry exit"
        return $stdout.Result + "`n" + $stderr.Result
    } finally { $process.Dispose() }
}

function Test-AuthAction {
    $hashes = @{
        'action.yml' = 'E42C1D07B2C211B52C2D64D9A232D3F7ED194562C9FECDEA63DFBA6ABFCA08BD'
        'dist/main/index.js' = '9F4584C50974E46628292FEACAE77EAA4BF4B49BB529A154A9321FCEFE0C226F'
        'dist/post/index.js' = '6B49C062009DEEBAAEC487CFAFD706C1838C2B6BB549398CA34C218831752647'
    }
    foreach ($file in $hashes.Keys) {
        Confirm-Check ((Get-FileHash -LiteralPath (Join-Path $AuthDirectory $file)).Hash -ceq $hashes[$file]) 'action digest'
    }
    # Keep the actual request construction, error formatter, outputs and post action.
    # Only the transport is replaced. Any unexpected request or socket fails the child.
    Write-Fixture "$scratch/transport.cjs" @'
const {Readable, Writable} = require('node:stream');
const env = process.env;
let requests = 0;
const deny = () => process.exit(90);
require('node:net').Socket.prototype.connect = deny;
require('node:dns').lookup = deny;
global.fetch = deny;
require('node:http').request = deny;
require('node:https').request = (options, reply) => {
    const host = options.hostname || options.host;
    const oidc = ++requests === 1;
    if (oidc ? host !== 'tokens.invalid' || options.method !== 'GET'
             : host !== 'sts.googleapis.com' || options.method !== 'POST') deny();
    const ok = env.FIXTURE_SUCCESS === 'True';
    const result = oidc ? {value: 'fixture-oidc-token'} :
        ok ? {access_token: 'fixture-exchange-token'} : {error: 'synthetic_rejection'};
    const request = new Writable({write(chunk, enc, done) { done(); }});
    request.setTimeout = () => request;
    request.on('finish', () => {
        const response = Readable.from([Buffer.from(JSON.stringify(result))]);
        response.statusCode = oidc || ok ? 200 : 403;
        response.headers = {'content-type': 'application/json'};
        reply(response);
    });
    return request;
};
process.on('exit', () => {
    if (requests !== (env.FIXTURE_ENTRY === 'main' ? 2 : 0)) process.exitCode = 91;
});
'@
    $provider = $google.GCP_WORKLOAD_IDENTITY_PROVIDER
    $https = "https://iam.googleapis.com/$provider"
    $audience = "//iam.googleapis.com/$provider"
    $sensitive = @($provider, $https, $audience, $google.GCP_PROJECT_ID, $google.GCP_SERVICE_ACCOUNT,
        'fixture-pool', 'fixture-provider', 'fixture-user', 'fixture-oidc-token', 'fixture-request-token', 'fixture-exchange-token')
    foreach ($probe in $provider, [Uri]::EscapeDataString($https),
            [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($provider))) {
        Confirm-Rejected 'leak detector' { Assert-PrivateLog $probe $sensitive }
    }
    $maskLog = (Write-GoogleMasks $google *>&1) -join "`n"
    foreach ($address in $https, $audience) {
        foreach ($form in $address, [Uri]::EscapeDataString($address)) {
            Confirm-Check ($maskLog.Contains('::add-mask::' + $form.Replace('%', '%25'))) 'audience mask'
        }
    }
    foreach ($success in $false, $true) {
        $dir = New-PrivateDirectory "$scratch/action-$success"
        $workspace = New-PrivateDirectory "$dir/work"
        $null = New-PrivateDirectory "$workspace/src"
        Write-Fixture "$dir/outputs" ''
        Write-Fixture "$dir/env" ''
        $main = Invoke-AuthEntry main $dir $success
        $post = Invoke-AuthEntry post $dir $success
        Confirm-Check ($post.Contains('Skipping credential cleanup')) 'auth post ran'
        if (!$success) {
            Confirm-Check ($main.Contains('failed to generate Google Cloud federated token')) 'exchange rejected'
        }
        $outputs = [IO.File]::ReadAllText("$dir/outputs")
        Confirm-Check ($outputs.Contains('credentials_file_path<<') -and $outputs.Contains('project_id<<')) 'action outputs'
        Confirm-Check ($outputs.Contains('auth_token<<') -eq $success) 'action token output'
        Confirm-Check ((Get-Item "$dir/env").Length -eq 0) 'no exported credentials'
        $files = @(Get-ChildItem -LiteralPath $workspace -File)
        Confirm-Check ($files.Count -eq 1 -and $files[0].Name -cmatch '^gha-creds-[a-z0-9]{16}\.json$') 'ADC file'
        $visible = (Read-VisibleLog "$maskLog`n$main`n$post") -join "`n"
        Assert-PrivateLog $visible $sensitive
    }
}

function New-Report([string] $Provider, [int] $Java) {
    $label = if ($Provider -eq 'bigquery') { 'BigQuery' } else { 'Snowflake' }
    $class = "com.approok.provider.${label}ProviderIT"
    $cases = foreach ($index in 2, 1) {
        $mode = if ($index -eq 1) { 'false' } else { 'true' }
        $marker = "$label live smoke passed (prefill=$mode, page IDs=2,3, pool closed)"
        @"
<testcase classname="$class" name="builderExecutesBoundOrderedPages(boolean)[$index]">
  <system-out><![CDATA[$marker
]]></system-out>
</testcase>
"@
    }
    @"
<testsuite name="$class" tests="2" failures="0" errors="0" skipped="0">
  <properties><property name="java.version" value="$Java.0.1"/></properties>
  $($cases -join "`n")
</testsuite>
"@
}

function Test-Reports {
    $java = 21
    foreach ($provider in 'bigquery', 'snowflake') {
        $xml = New-Report $provider $java
        $path = Join-Path $scratch "TEST-$(([xml]$xml).testsuite.name).xml"
        try {
            Confirm-Rejected 'missing report' { Assert-CloudReport $path $provider $java 0 }
            Write-Fixture $path $xml
            Assert-CloudReport $path $provider $java 0
            Confirm-Rejected 'Maven failure' { Assert-CloudReport $path $provider $java 1 }
            $other = if ($provider -eq 'bigquery') { 'snowflake' } else { 'bigquery' }
            Confirm-Rejected 'other provider' { Assert-CloudReport $path $other $java 0 }
            Confirm-Rejected 'wrong runtime' { Assert-CloudReport $path $provider 25 0 }
            $first = [regex]::Match($xml, '(?s)<system-out>.*?</system-out>').Value
            $second = $first.Replace('true', 'false')
            $invalid = @{
                malformed = '<testsuite>'
                dtd = '<!DOCTYPE testsuite [<!ENTITY x "ignored">]>' + $xml
                count = $xml.Replace('tests="2"', 'tests="3"')
                skipped = $xml.Replace('skipped="0"', 'skipped="1"')
                failure = $xml.Replace('failures="0"', 'failures="1"')
                error = $xml.Replace('errors="0"', 'errors="1"')
                recordSkip = $xml.Replace('</testcase>', '<skipped/></testcase>')
                recordError = $xml.Replace('</testcase>', '<error/></testcase>')
                recordFailure = $xml.Replace('</testcase>', '<failure/></testcase>')
                foreign = $xml.Replace('classname="com.', 'classname="other.')
                wrongSuite = $xml.Replace('testsuite name="com.', 'testsuite name="other.')
                wrongIndex = $xml.Replace('[1]', '[2]')
                reversed = $xml.Replace('[1]', '[0]').Replace('[2]', '[1]').Replace('[0]', '[2]')
                repeated = $xml.Replace('prefill=false', 'prefill=true')
                missing = $xml.Replace($first, '')
                doubled = $xml.Replace($first, "$first$first")
                stacked = $xml.Replace($second, '').Replace($first, "$first$second")
                suiteOnly = $xml.Replace($first, '').Replace('</testsuite>', "$first</testsuite>")
                wrongMarker = $xml.Replace('live smoke passed', 'live check passed')
                wrongProvider = $xml.Replace(' live smoke', 'Other live smoke')
                wrongPage = $xml.Replace('2,3', '3,2')
                openPool = $xml.Replace('pool closed', 'pool open')
                suffix = $xml.Replace('pool closed)', 'pool closed) extra')
                noVersion = $xml.Replace('java.version', 'jdk.version')
                badVersion = $xml.Replace("$Java.0.1", "${Java}0.0.1")
                extra = $xml.Replace('</testsuite>', '<testcase/></testsuite>')
            }
            foreach ($key in $invalid.Keys) {
                Write-Fixture $path $invalid[$key]
                Confirm-Rejected "report $key" { Assert-CloudReport $path $provider $java 0 }
            }
            Write-Fixture $path (New-Report $provider 25)
            Confirm-Rejected 'Java 25 report' { Assert-CloudReport $path $provider $java 0 }
            Confirm-Rejected 'Java 25 selection and report' { Assert-CloudReport $path $provider 25 0 }
        } finally {
            [IO.File]::Delete($path)
        }
    }
}

function Test-Preflight {
    $review = @{ type = 'required_reviewers'; prevent_self_review = $true
        reviewers = @(@{ type = 'User'; reviewer = @{ id = 42; login = 'fixture' } }) }
    $policy = @{ protected_branches = $false; custom_branch_policies = $true }
    $branch = @{ type = 'branch'; name = 'main' }
    $page = @{ total_count = 1; branch_policies = @($branch) }
    foreach ($provider in 'bigquery', 'snowflake') {
        $context = @{ event_name = 'workflow_dispatch'; repository = 'approok/AppRook'; ref = 'refs/heads/main'
            sha = $sha; workflow_sha = $sha; expected_sha = $sha; provider = $provider; run_id = '101'
            run_attempt = '1'; debug = $false }
        $environment = @{ name = "$provider-live"; protection_rules = @($review); deployment_branch_policy = $policy }
        Assert-CloudPreflight $context $environment @($page)
        foreach ($change in @(
            @{ event_name = 'pull_request' }, @{ event_name = 'schedule' }, @{ repository = 'fork/AppRook' },
            @{ ref = 'refs/tags/main' }, @{ ref = 'refs/heads/other' }, @{ sha = 'b' * 40 },
            @{ workflow_sha = 'b' * 40 }, @{ expected_sha = 'b' * 40 }, @{ expected_sha = 'abc' },
            @{ provider = 'other' }, @{ run_id = '' }, @{ run_attempt = '' }, @{ run_attempt = '2' },
            @{ run_attempt = '01' }, @{ debug = $true }
        )) {
            $bad = $context.Clone()
            foreach ($key in $change.Keys) { $bad[$key] = $change[$key] }
            Confirm-Rejected "preflight $key" { Assert-CloudPreflight $bad $environment @($page) }
        }
        foreach ($rules in @(
            @{ name = 'other' }, @{ deployment_branch_policy = $null },
            @{ deployment_branch_policy = @{ protected_branches = $true; custom_branch_policies = $false } },
            @{ protection_rules = @() }, @{ protection_rules = @(@{ type = 'wait_timer' }) }
        )) {
            $bad = $environment.Clone()
            foreach ($key in $rules.Keys) { $bad[$key] = $rules[$key] }
            Confirm-Rejected "environment $key" { Assert-CloudPreflight $context $bad @($page) }
        }
        foreach ($key in 'prevent_self_review','reviewers') {
            foreach ($value in $null, $false, 'true') {
                $bad = $environment.Clone()
                $rule = $review.Clone()
                if ($null -eq $value) { $rule.Remove($key) } else { $rule[$key] = $value }
                $bad.protection_rules = @($rule)
                Confirm-Rejected "reviewer $key" { Assert-CloudPreflight $context $bad @($page) }
            }
        }
        foreach ($item in @{name='main'}, @{type='tag';name='main'}, @{type='branch';name='main*'}) {
            $bad = @{total_count=1; branch_policies=@($item)}
            Confirm-Rejected 'branch restriction' { Assert-CloudPreflight $context $environment @($bad) }
        }
        foreach ($bad in @{total_count=2;branch_policies=@($branch)}, @{total_count=1;branch_policies=@($branch,$branch)}) {
            Confirm-Rejected 'policy count' { Assert-CloudPreflight $context $environment @($bad) }
        }
        Confirm-Rejected 'extra page' { Assert-CloudPreflight $context $environment @($page, $page) }
        foreach ($status in 403, 404) {
            Confirm-Rejected 'environment unavailable' { Assert-CloudPreflight $context @{status=$status} @($page) }
        }
        Test-Results $context
    }
}

function Test-Results($Context) {
    $selected = $Context.provider
    $other = if ($selected -eq 'snowflake') { 'bigquery' } else { 'snowflake' }
    $pre = @{ result='success'; run_id='101'; run_attempt='1'; provider=$selected; sha=$sha }
    $value = "101|1|$selected|$sha|21|2/2"
    $wrongJava = $value.Replace('|21|','|25|')
    $outputs = @{result_21=$value}
    $jobs = @{ $selected = @{ result='success'; outputs=$outputs }; $other = @{ result='skipped'; outputs=@{} } }
    Assert-CloudResults $Context $pre $jobs
    foreach ($bad in @{}, @{result_25=$wrongJava}, @{result_21=$value; result_25=$wrongJava},
            @{result_21=$value; result_25=$value}, @{result_21=$value; result_25=''}) {
        $jobs[$selected].outputs = $bad
        Confirm-Rejected 'missing or extra result key' { Assert-CloudResults $Context $pre $jobs }
    }
    foreach ($bad in '', $wrongJava, $value.Replace('101|','102|'), $value.Replace('|1|','|2|'),
            $value.Replace($sha,'b' * 40), $value.Replace($selected,$other), $value.Replace('2/2','1/2')) {
        $jobs[$selected].outputs = @{result_21=$bad}
        Confirm-Rejected 'invalid result_21' { Assert-CloudResults $Context $pre $jobs }
    }
    $jobs[$selected].outputs = $outputs
    foreach ($key in 'provider','sha','run_id','run_attempt','result') {
        $bad = $pre.Clone()
        $bad[$key] = 'stale'
        Confirm-Rejected "previous preflight $key" { Assert-CloudResults $Context $bad $jobs }
    }
    foreach ($result in 'failure','cancelled','skipped') {
        $jobs[$selected].result = $result
        Confirm-Rejected $result { Assert-CloudResults $Context $pre $jobs }
    }
    $jobs[$selected].result = 'success'
    $jobs[$other].result = 'success'
    Confirm-Rejected 'second provider' { Assert-CloudResults $Context $pre $jobs }
    $jobs[$other].result = 'skipped'
    $again = $Context.Clone()
    $again.run_attempt = '2'
    foreach ($rerun in 'preflight','failed','all','summary') {
        $fresh = $pre.Clone()
        if ($rerun -in 'preflight','all') { $fresh.run_attempt = '2' }
        $jobs[$selected].outputs = $outputs.Clone()
        if ($rerun -in 'all','failed') { $jobs[$selected].outputs.result_21 = $outputs.result_21.Replace('|1|','|2|') }
        Confirm-Rejected "rerun $rerun" { Assert-CloudResults $again $fresh $jobs }
    }
}

function Test-GoogleInputs {
    $calls = @{ count = 0 }
    function Invoke-Identity($Values) {
        Assert-GoogleInputs $Values
        $calls.count++
    }
    Invoke-Identity $google
    $invalid = @{
        GCP_PROJECT_ID = '1project'
        BIGQUERY_LOCATION = 'moon-1'
        GCP_SERVICE_ACCOUNT = 'fixture-user@other-project.iam.gserviceaccount.com'
        GCP_WORKLOAD_IDENTITY_PROVIDER = $google.GCP_WORKLOAD_IDENTITY_PROVIDER.Replace('123456789012','project')
    }
    foreach ($key in $google.Keys) {
        foreach ($value in $null, '', ' ', " $($google[$key])", "$($google[$key])`n", $invalid[$key]) {
            $values = $google.Clone()
            $values[$key] = $value
            Confirm-Rejected "Google input $key" { Invoke-Identity $values }
        }
    }
    Confirm-Check ($calls.count -eq 1) 'no auth on invalid inputs'
}

function Test-Workflow {
    $yaml = [IO.File]::ReadAllText($workflow).Replace("`r", '')
    $pins = [regex]::Matches($yaml, '(?m)^\s*-?\s*uses:\s*(\S+)')
    Confirm-Check ($pins.Count -ge 5) 'checkout, setup and auth'
    foreach ($pin in $pins) {
        Confirm-Check ($pin.Groups[1].Value -cmatch '@[a-f0-9]{40}$') 'action SHA'
    }
    Confirm-Check ($yaml -cmatch 'google-github-actions/auth@7c6bc770dae815cd3e89ee6cdf493a5fab2cc093\b') 'auth revision'
    Confirm-Check ($yaml -match 'workflow_dispatch:' -and $yaml -notmatch
        '(?m)^\s*(pull_request(_target)?|push|schedule|workflow_run|workflow_call):|upload-artifact|actions/cache') 'manual only'
    foreach ($shell in [regex]::Matches($yaml, '(?ms)^        run:.*?(?=^        \S|^      - |^  \S|\z)')) {
        Confirm-Check ($shell.Value -notmatch '\$\{\{\s*(inputs\.|github\.event\.inputs)') 'no input as shell code'
    }
    Confirm-Check ([regex]::Matches($yaml,'id-token:\s*write').Count -eq 1) 'one OIDC grant'
    Confirm-Check ([regex]::Matches($yaml,'contents:\s*read').Count -eq 2) 'read grants'
    Confirm-Check ([regex]::Matches($yaml,'permissions:\s*\{\s*\}').Count -ge 2) 'empty permissions'
    Confirm-Check ($yaml -notmatch 'persist-credentials:\s*true|cancel-in-progress:\s*true|secrets\.GITHUB_TOKEN') 'job isolation'
    Confirm-Check ($yaml -notmatch '\b(?:matrix|max-parallel)\s*:|\bmatrix[.\[]|\bresult_25\b') 'no Java matrix or Java 25 output'
    $jobs = [regex]::Matches($yaml, '(?ms)^  [\w-]+:[ \t]*\n.*?(?=^  [\w-]+:[ \t]*\n|\z)')
    foreach ($provider in 'bigquery','snowflake') {
        $blocks = @($jobs | Where-Object { $_.Value -match "environment:\s*(?:name:\s*)?$provider-live\b" })
        Confirm-Check ($blocks.Count -eq 1) "$provider environment"
        $block = $blocks[0].Value
        $condition = [regex]::Match($block, '(?ms)^    if:\s*(.*?)(?=^    \S|\z)').Groups[1].Value
        foreach ($pattern in "github\.run_attempt\s*==\s*'1'", 'github\.run_id', 'github\.sha',
                'needs\.\S+\.outputs\.run_id', 'outputs\.run_attempt', 'outputs\.sha', 'outputs\.provider',
                'result\s*==\s*[''"]success', $provider) {
            Confirm-Check ($condition -match $pattern) "$provider admission"
        }
        Confirm-Check ($condition -notmatch '\|\|') 'no alternative admission'
        $versions = [regex]::Matches($block, '(?m)^[ \t]*java-version:[ \t]*(.*)$')
        Confirm-Check ($versions.Count -eq 1 -and $versions[0].Groups[1].Value -match
            '^(?:21|"21"|''21'')[ \t]*(?:#.*)?$') "$provider Java 21 only"
        Confirm-Check ([regex]::Matches($block, '(?m)^[ \t]*result_21:').Count -eq 1) "$provider single result_21"
        foreach ($pattern in 'timeout-minutes:\s*20', 'ubuntu-', 'persist-credentials:\s*false', 'always\(\)') {
            Confirm-Check ($block -match $pattern) "$provider job"
        }
        if ($provider -eq 'snowflake') {
            Confirm-Check ($block -notmatch 'id-token|GCP_|GOOGLE_|google-github-actions') 'Snowflake isolation'
            continue
        }
        foreach ($pattern in 'id-token:\s*write', 'create_credentials_file:\s*true',
                'cleanup_credentials:\s*true', 'export_environment_variables:\s*false',
                'project_id:\s*\$\{\{\s*secrets\.GCP_PROJECT_ID', 'service_account:\s*\$\{\{\s*secrets\.GCP_SERVICE_ACCOUNT',
                'workload_identity_provider:\s*\$\{\{\s*secrets\.GCP_WORKLOAD_IDENTITY_PROVIDER',
                'APPROOK_IT_BIGQUERY_PROJECT:\s*\$\{\{\s*secrets\.GCP_PROJECT_ID',
                'APPROOK_IT_BIGQUERY_LOCATION:\s*\$\{\{\s*secrets\.BIGQUERY_LOCATION', 'path:\s*src\b') {
            Confirm-Check ($block -match $pattern) 'federation input'
        }
        $auth = [regex]::Match($block, '(?ms)^      - (?:(?!^      - ).)*?uses: google-github-actions/auth@.*?(?=^      - |\z)').Value
        $id = [regex]::Match($auth, '(?m)\bid:\s*([\w-]+)').Groups[1].Value
        Confirm-Check ($id.Length -gt 0) 'auth step id'
        $references = [regex]::Matches($yaml, "steps\.$id\b[^\s}]*")
        Confirm-Check ($references.Count -gt 0) 'auth output consumed'
        foreach ($reference in $references) {
            Confirm-Check ($reference.Value -ceq "steps.$id.outputs.credentials_file_path") 'only ADC output'
        }
        Confirm-Check ($yaml -notmatch 'outputs\.(project_id|auth_token)|toJSON\(\s*steps|steps\[') 'no auth output forwarding'
    }
    $policy = $yaml + [IO.File]::ReadAllText($runner)
    foreach ($pattern in '2026-03-10', 'application/vnd\.github\+json', 'X-GitHub-Api-Version',
            'deployment-branch-policies', 'prevent_self_review', 'Assert-CloudPreflight',
            'Assert-CloudResults', 'Assert-GoogleInputs', 'Write-GoogleMasks') {
        Confirm-Check ($policy -match $pattern) 'workflow checks'
    }
}

function Test-Adc {
    $name = 'gha-creds-1234567890abcdef.json'
    foreach ($case in 'success','no-output','never-created','already-removed','preexisting',
            'mismatch','outside','multiple','hardlink','delete-error','still-present','unsafe') {
        $workspace = New-PrivateDirectory "$scratch/work-$case"
        $null = New-PrivateDirectory "$workspace/src"
        $state = Join-Path $scratch "state-$case"
        $path = Join-Path $workspace $name
        $other = Join-Path $scratch "keep-$case"
        Write-Fixture $other 'preserve'
        if ($case -eq 'preexisting') {
            Write-Fixture $path 'existing'
            Confirm-Rejected $case { Initialize-CloudWorkspace $workspace $state }
            Confirm-Check ([IO.File]::ReadAllText($path) -ceq 'existing') 'existing ADC retained'
            continue
        }
        Initialize-CloudWorkspace $workspace $state
        if ($case -ne 'never-created') {
            if ($case -eq 'hardlink') { $null = New-Item -ItemType HardLink -Path $path -Target $other }
            else { Write-Fixture $path '{"type":"external_account"}' }
        }
        switch ($case) {
            'success' {
                Confirm-Check ((Get-CloudAdc $workspace $state $path) -ceq $path) 'ADC handoff'
                Remove-CloudAdc $workspace $state $path
            }
            'already-removed' {
                [IO.File]::Delete($path)
                Remove-CloudAdc $workspace $state $path
            }
            { $_ -in 'no-output','never-created' } {
                Confirm-Rejected 'no ADC handoff' { Get-CloudAdc $workspace $state '' }
                Remove-CloudAdc $workspace $state ''
            }
            'unsafe' { Confirm-Rejected $case { Remove-CloudAdc $workspace $state $path -ProcessesStopped:$false } }
            { $_ -in 'delete-error','still-present' } {
                & {
                    function Remove-CloudFile { if ($case -eq 'delete-error') { throw 'synthetic delete failure' } }
                    Confirm-Rejected $case { Remove-CloudAdc $workspace $state $path }
                }
            }
            default {
                $candidate = $path
                if ($case -eq 'outside') { $candidate = $other }
                if ($case -eq 'mismatch') { $candidate = Join-Path $workspace 'gha-creds-aaaaaaaaaaaaaaaa.json' }
                if ($case -eq 'multiple') { Write-Fixture "$workspace/gha-creds-bbbbbbbbbbbbbbbb.json" 'second' }
                Confirm-Rejected $case { Get-CloudAdc $workspace $state $candidate }
                Confirm-Rejected $case { Remove-CloudAdc $workspace $state $candidate }
            }
        }
        $retained = $case -notin 'success','already-removed','never-created','no-output'
        Confirm-Check ([IO.File]::Exists($path) -eq $retained) "ADC cleanup $case"
        Confirm-Check ([IO.File]::ReadAllText($other) -ceq 'preserve') 'external file retained'
    }
}

function Set-BroadAccess([string] $Path) {
    if ($IsWindows) {
        $acl = Get-Acl -LiteralPath $Path
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
            [Security.Principal.SecurityIdentifier]::new('S-1-1-0'), 'Read', 'Allow'))
        Set-Acl -LiteralPath $Path -AclObject $acl
    } else {
        $mode = if ([IO.Directory]::Exists($Path)) { 493 } else { 420 }
        [IO.File]::SetUnixFileMode($Path, [IO.UnixFileMode]$mode)
    }
}

function Test-Jdbc {
    $source = New-PrivateDirectory "$scratch/source"
    $root = New-PrivateDirectory "$scratch/product"
    $private = New-PrivateDirectory "$scratch/private"
    $key = Join-Path $source 'synthetic.p8'
    $adc = Join-Path $source 'user.json'
    $config = Join-Path $source 'snow.json'
    $rsa = [Security.Cryptography.RSA]::Create(2048)
    try {
        $pbe = [Security.Cryptography.PbeParameters]::new('Aes256Cbc', [Security.Cryptography.HashAlgorithmName]::SHA256, 10000)
        $pem = $rsa.ExportEncryptedPkcs8PrivateKeyPem($passphrase, $pbe)
        $syntheticKey = $rsa.ExportPkcs8PrivateKeyPem()
    } finally { $rsa.Dispose() }
    Write-Fixture $key $pem
    $properties = @{
        user = 'FIXTURE_USER'; warehouse = 'FIXTURE_WH'; role = 'FIXTURE_ROLE'; db = 'FIXTURE_DB'; schema = 'FIXTURE_SCHEMA'
        authenticator = 'SNOWFLAKE_JWT'; ssl = $true; ocspFailOpen = $false; private_key_file = $key
        private_key_pwd = $passphrase; loginTimeout = 1
    }
    $snow = @{url="jdbc:snowflake://$server/";properties=$properties;poolSize=2;preInitialize=$true}
    $original = $snow | ConvertTo-Json -Compress
    Write-Fixture $config $original
    $env:APPROOK_IT_SNOWFLAKE_CONFIG = $config
    $env:SNOWFLAKE_TEST_HOST = $server
    $env:APPROOK_IT_BIGQUERY_PROJECT = $google.GCP_PROJECT_ID
    $env:APPROOK_IT_BIGQUERY_LOCATION = $google.BIGQUERY_LOCATION
    $env:GOOGLE_APPLICATION_CREDENTIALS = $adc
    $user = @{type='authorized_user'; client_id='fixture-client'; client_secret='fixture-secret'; refresh_token='fixture-refresh'}
    $userJson = $user | ConvertTo-Json -Compress
    Write-Fixture $adc $userJson
    $env:ACTIONS_ID_TOKEN_REQUEST_TOKEN = 'fixture-oidc'
    $env:GITHUB_OUTPUT = "$private/commands"
    $calls = @{tls=0; maven=0; mutate=$false; failTls=$false; expected=$userJson}
    function Assert-CloudTls([string] $ServerName) {
        $calls.tls++
        Confirm-Check ($ServerName -ceq $server) 'validated SNI'
        if ($calls.mutate) {
            Write-Fixture $config '{}'
            Write-Fixture $key 'changed after validation'
        }
        if ($calls.failTls) { throw 'synthetic TLS failure' }
    }
    function Invoke-CloudMaven($Provider, $Environment) {
        $calls.maven++
        $allowed = if ($Provider -eq 'bigquery') {
            'APPROOK_IT_BIGQUERY_PROJECT','APPROOK_IT_BIGQUERY_LOCATION','GOOGLE_APPLICATION_CREDENTIALS'
        } else { 'APPROOK_IT_SNOWFLAKE_CONFIG' }
        $envText = $Environment | ConvertTo-Json -Compress
        Assert-PrivateLog $envText @($server,$passphrase,'fixture-secret','fixture-refresh','FIXTURE_USER','fixture-oidc')
        foreach ($name in $Environment.Keys) {
            Confirm-Check ($name -in $allowed -or $name -in @('JAVA_HOME','MAVEN_HOME','PATH','SystemRoot',
                'WINDIR','HOME','TMP','TEMP','TMPDIR','USERPROFILE','PATHEXT','ComSpec')) "child environment $name"
        }
        if ($Provider -eq 'bigquery') {
            $copy = $Environment.GOOGLE_APPLICATION_CREDENTIALS
            Confirm-Check ($copy -ne $adc -and [IO.File]::Exists($copy)) 'private ADC'
            $value = [IO.File]::ReadAllText($copy) | ConvertFrom-Json -AsHashtable
            Confirm-Check ($value.type -ceq ($calls.expected | ConvertFrom-Json).type) 'selected ADC'
            Confirm-Check ($Environment.APPROOK_IT_BIGQUERY_PROJECT -ceq $google.GCP_PROJECT_ID) 'test project'
            Confirm-Check ($Environment.APPROOK_IT_BIGQUERY_LOCATION -ceq $google.BIGQUERY_LOCATION) 'test location'
        } else {
            Confirm-Check ($calls.tls -eq 1) 'TLS before Maven'
            $copy = $Environment.APPROOK_IT_SNOWFLAKE_CONFIG
            Confirm-Check ($copy -ne $config -and [IO.File]::Exists($copy)) 'private JSON'
            $raw = [IO.File]::ReadAllText($copy)
            $model = $raw | ConvertFrom-Json -AsHashtable
            $p = $model.properties
            Confirm-Check ($model.url.TrimEnd('/') -in "jdbc:snowflake://$server","jdbc:snowflake://${server}:443") 'same host'
            Confirm-Check ($p.private_key_file -ne $key -and [IO.File]::ReadAllText($p.private_key_file).Trim() -ceq $pem.Trim()) 'key copy'
            Confirm-Check ($p.private_key_pwd -ceq $passphrase -and $p.ssl -eq $true -and $p.ocspFailOpen -eq $false) 'protected settings'
            Confirm-Check ([regex]::Matches($raw, '"JDBC_QUERY_RESULT_FORMAT"\s*:').Count -eq 1 -and
                $p.JDBC_QUERY_RESULT_FORMAT -ceq 'JSON') 'one JSON result format'
        }
        Confirm-Check ([IO.Path]::GetRelativePath($private, $copy) -notmatch '^\.\.') 'copy under private directory'
    }
    function Test-Call([string] $Provider, [bool] $Accept, [bool] $Ci = $false) {
        $calls.tls = $calls.maven = 0
        $operation = { Invoke-CloudJdbc $Provider $root $private -Ci:$Ci }
        if ($Accept) {
            $log = (& $operation *>&1) -join "`n"
            Assert-PrivateLog $log @($server,$passphrase,'FIXTURE_USER','fixture-secret')
        } else { Confirm-Rejected "$Provider input" $operation }
        Confirm-Check ($calls.maven -eq [int]$Accept) 'live Maven calls'
        Confirm-Check ($calls.tls -eq [int]($Provider -eq 'snowflake' -and ($Accept -or $calls.failTls))) 'TLS calls'
    }

    Test-Call snowflake $true
    Confirm-Check ([IO.File]::ReadAllText($config) -ceq $original -and [IO.File]::ReadAllText($key) -ceq $pem) 'original inputs'
    $calls.mutate = $true
    Test-Call snowflake $true
    $calls.mutate = $false
    Write-Fixture $key $pem
    Write-Fixture $config $original
    $calls.failTls = $true
    Test-Call snowflake $false
    $calls.failTls = $false
    foreach ($format in '"JSON"', '"ARROW"', '"json"', '""', 'null', '5', 'true', '[]', '{}',
            '"JSON","jdbc_query_result_format":"JSON"', '"JSON","JDBC_QUERY_RESULT_FOR\u004dAT":"JSON"') {
        $raw = $original.Replace('"properties":{', ('"properties":{"JDBC_QUERY_RESULT_FORMAT":' + $format + ','))
        Write-Fixture $config $raw
        Test-Call snowflake ($format -ceq '"JSON"')
        Confirm-Check ([IO.File]::ReadAllText($config) -ceq $raw) 'unchanged format source'
    }
    foreach ($change in @(
        @{loginTimeout=0}, @{loginTimeout=31}, @{loginTimeout='1'}, @{loginTimeout=30}, @{ssl='true'},
        @{ssl=$false}, @{ocspFailOpen=$true}, @{disableOCSPChecks=$true}, @{insecureMode=$true}, @{proxyHost='other'},
        @{user='lower'}, @{db=''}, @{role='BAD NAME'}, @{schema=$null}, @{warehouse=1}, @{authenticator='externalbrowser'},
        @{private_key_pwd=''}, @{private_key_file='relative.p8'}, @{private_key_file="$source/missing.p8"}
    )) {
        $bad = $snow.Clone()
        $bad.properties = $properties.Clone()
        foreach ($field in $change.Keys) { $bad.properties[$field] = $change[$field] }
        Write-Fixture $config ($bad | ConvertTo-Json -Compress)
        Test-Call snowflake ($field -eq 'loginTimeout' -and $change[$field] -eq 30)
    }
    foreach ($suffix in ':443/', '', ':444/', '/db', '/?role=other', '/#fragment', '%2F', '.other', '@other.snowflakecomputing.com/') {
        Write-Fixture $config $original.Replace("$server/", "$server$suffix")
        Test-Call snowflake ($suffix -in ':443/','')
    }
    foreach ($raw in ($original + '{}'), "/*test*/$original", $original.Replace('"properties":', '"extra":0,"properties":'),
            $original.Replace('"url":','"URL":"x","url":'), $original.Replace('"user":','"u\u0073er":"X","user":'),
            $original.Replace('"poolSize":2','"poolSize":0'), $original.Replace('"preInitialize":true','"preInitialize":1'),
            $original.Replace($server,'other.snowflakecomputing.com')) {
        Write-Fixture $config $raw
        Test-Call snowflake $false
    }
    Write-Fixture $config $original
    Write-Fixture $key 'not an encrypted key'
    Test-Call snowflake $false
    Write-Fixture $key $pem
    $missingPassword = $snow.Clone()
    $missingPassword.properties = $properties.Clone()
    $missingPassword.properties.Remove('private_key_pwd')
    Write-Fixture $config ($missingPassword | ConvertTo-Json -Compress)
    Test-Call snowflake $false
    Write-Fixture $config $original
    $env:SNOWFLAKE_IT_KEY_P8 = $pem
    $env:SNOWFLAKE_IT_KEY_PASSPHRASE = $passphrase
    foreach ($name in 'user','role','warehouse','db','schema') {
        [Environment]::SetEnvironmentVariable("SNOWFLAKE_IT_$($name.ToUpperInvariant())",$properties[$name])
    }
    $env:APPROOK_IT_SNOWFLAKE_CONFIG = $null
    Test-Call snowflake $true $true
    Confirm-Check (!$env:SNOWFLAKE_IT_KEY_P8 -and !$env:SNOWFLAKE_IT_KEY_PASSPHRASE) 'clear CI inputs'
    $env:APPROOK_IT_SNOWFLAKE_CONFIG = $config
    $env:SNOWFLAKE_TEST_HOST = $server
    Test-Call bigquery $true
    $service = @{type='service_account'; project_id=$google.GCP_PROJECT_ID; client_email=$google.GCP_SERVICE_ACCOUNT
        private_key=$syntheticKey; private_key_id='f' * 40; client_id='123456789012345678901'
        token_uri='https://oauth2.googleapis.com/token'; universe_domain='googleapis.com'}
    $calls.expected = $service | ConvertTo-Json -Compress
    Write-Fixture $adc $calls.expected
    Test-Call bigquery $true
    $service.Remove('private_key')
    Write-Fixture $adc ($service | ConvertTo-Json -Compress)
    Test-Call bigquery $false
    $calls.expected = $userJson
    foreach ($change in @(
        @{type='unknown'}, @{type='external_account'}, @{client_id=''}, @{refresh_token=$null}, @{client_secret=17},
        @{credential_source=@{executable=@{command='never-run'}}}, @{universe_domain='other.invalid'},
        @{token_uri='https://other.invalid/token'}, @{token_uri='https://oauth2.googleapis.com/token?x'},
        @{token_uri='https://oauth2.googleapis.com/token'}, @{auth_uri='https://other.invalid'}
    )) {
        $bad = $user.Clone()
        foreach ($field in $change.Keys) { $bad[$field] = $change[$field] }
        Write-Fixture $adc ($bad | ConvertTo-Json -Compress)
        Test-Call bigquery ($field -eq 'token_uri' -and $change[$field] -ceq 'https://oauth2.googleapis.com/token')
    }
    Write-Fixture $adc $userJson.Replace('"type":','"TYPE":"service_account","type":')
    Test-Call bigquery $false
    Write-Fixture $adc $userJson
    foreach ($entry in 'APPROOK_IT_BIGQUERY_PROJECT','APPROOK_IT_BIGQUERY_LOCATION','GOOGLE_APPLICATION_CREDENTIALS') {
        $previous = [Environment]::GetEnvironmentVariable($entry)
        foreach ($value in '', ' bad', "bad`nvalue") {
            [Environment]::SetEnvironmentVariable($entry,$value)
            Test-Call bigquery $false
        }
        [Environment]::SetEnvironmentVariable($entry,$previous)
    }
    foreach ($item in $adc, $config, $key) {
        $provider = if ($item -eq $adc) { 'bigquery' } else { 'snowflake' }
        $link = "$item.link"
        $null = New-Item -ItemType HardLink -Path $link -Target $item
        Test-Call $provider $false
        [IO.File]::Delete($link)
        $content = [IO.File]::ReadAllText($item)
        Set-BroadAccess $item
        Test-Call $provider $false
        [IO.File]::Delete($item)
        Write-Fixture $item $content
    }
    Write-Fixture "$root/inside.json" $userJson
    $env:GOOGLE_APPLICATION_CREDENTIALS = "$root/inside.json"
    Test-Call bigquery $false
    $linked = Join-Path $scratch 'redirect'
    $kind = if ($IsWindows) { 'Junction' } else { 'SymbolicLink' }
    $null = New-Item -ItemType $kind -Path $linked -Target $source
    $env:GOOGLE_APPLICATION_CREDENTIALS = "$linked/user.json"
    Test-Call bigquery $false
    [IO.Directory]::Delete($linked)
    $env:GOOGLE_APPLICATION_CREDENTIALS = "$source/absent.json"
    Test-Call bigquery $false
    $env:GOOGLE_APPLICATION_CREDENTIALS = $adc
    Confirm-Check ([IO.File]::ReadAllText($adc) -ceq $userJson) 'original ADC'
}

function Test-Tls {
    # Only this in-memory copy dials loopback and trusts the ephemeral certificate.
    # Leave the client's DNS name, SNI, validation, cancellation and disposal intact.
    Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Threading;
using System.Threading.Tasks;

public sealed class LocalTls : IDisposable {
    readonly TcpListener listener = new TcpListener(IPAddress.Loopback, 0);
    readonly CancellationTokenSource limit = new CancellationTokenSource(TimeSpan.FromSeconds(6));
    readonly X509Certificate2 certificate;
    readonly string scenario;
    public string Name { get; private set; }
    public bool Closed { get; private set; }
    public Task Finished { get; }
    public int Port => ((IPEndPoint)listener.LocalEndpoint).Port;

    public LocalTls(string host, string scenario) {
        this.scenario = scenario;
        using var key = RSA.Create(2048);
        var request = new CertificateRequest("CN=fixture.invalid", key, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        var names = new SubjectAlternativeNameBuilder();
        names.AddDnsName(scenario == "wrong-name" ? "other.invalid" : host);
        request.CertificateExtensions.Add(names.Build());
        using var generated = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-1), DateTimeOffset.UtcNow.AddMinutes(5));
        certificate = X509CertificateLoader.LoadPkcs12(generated.Export(X509ContentType.Pfx), null,
            OperatingSystem.IsWindows() ? X509KeyStorageFlags.UserKeySet : X509KeyStorageFlags.EphemeralKeySet);
        listener.Start();
        Finished = Serve();
    }

    public SslClientAuthenticationOptions Options(SslClientAuthenticationOptions options, CancellationTokenSource source) {
        if (options.RemoteCertificateValidationCallback != null || options.CertificateChainPolicy != null)
            throw new InvalidOperationException("Expected normal certificate validation");
        if (scenario != "untrusted") {
            options.CertificateChainPolicy = new X509ChainPolicy {
                TrustMode = X509ChainTrustMode.CustomRootTrust,
                RevocationMode = X509RevocationMode.NoCheck
            };
            options.CertificateChainPolicy.CustomTrustStore.Add(certificate);
        }
        if (scenario == "cancel") source.CancelAfter(100);
        return options;
    }

    async Task Serve() {
        using var client = await listener.AcceptTcpClientAsync(limit.Token);
        using var stream = client.GetStream();
        using var tls = new SslStream(stream, true);
        var buffer = new byte[1024];
        try {
            if (scenario != "timeout" && scenario != "cancel") {
                await tls.AuthenticateAsServerAsync(new SslServerAuthenticationOptions {
                    ServerCertificateSelectionCallback = (_, name) => { Name = name; return certificate; }
                }, limit.Token);
            }
            while (await stream.ReadAsync(buffer.AsMemory(), limit.Token) != 0) {}
            Closed = true;
        } catch (IOException) { Closed = true; }
    }
    public void Dispose() {
        limit.Cancel();
        listener.Stop();
        limit.Dispose();
        certificate.Dispose();
    }
}
'@
    $body = (Get-Command Assert-CloudTls).Definition
    Confirm-Check ($body -notmatch 'RemoteCertificateValidationCallback|CustomTrustStore|ServerCertificateValidationCallback') 'normal trust'
    $connect = '\.ConnectAsync\(\s*\$ServerName\s*,\s*443\s*,\s*\$(\w+)\.Token\s*\)'
    $handshake = '\.AuthenticateAsClientAsync\(\s*\$(\w+)\s*,\s*\$(\w+)\.Token\s*\)'
    Confirm-Check ([regex]::Matches($body,$connect).Count -eq 1 -and
        [regex]::Matches($body,$handshake).Count -eq 1) 'bounded DNS, TCP and TLS'
    Confirm-Check ([regex]::Match($body,$connect).Groups[1].Value -eq
        [regex]::Match($body,$handshake).Groups[2].Value) 'single TLS deadline'
    Confirm-Check ($body -match 'FromSeconds\(30\)|30000') 'TLS timeout'
    $local = $body -replace $connect, '.ConnectAsync([Net.IPAddress]::Loopback, $$probe.Port, $$$1.Token)'
    $local = $local -replace $handshake, '.AuthenticateAsClientAsync($$probe.Options($$$1, $$$2), $$$2.Token)'
    foreach ($case in 'success','wrong-name','untrusted','timeout','cancel') {
        $probe = [LocalTls]::new($server,$case)
        try {
            $code = $local
            if ($case -eq 'timeout') { $code = $code.Replace('FromSeconds(30)','FromMilliseconds(250)').Replace('30000','250') }
            $client = [scriptblock]::Create($code)
            $errorText = ''
            try { $log = (& $client $server *>&1) -join "`n" }
            catch { $errorText = $_.Exception.Message; $log = '' }
            Confirm-Check (($errorText -eq '') -eq ($case -eq 'success')) "TLS $case"
            Assert-PrivateLog "$log$errorText" @($server,'fixture-tenant')
            $null = $probe.Finished.GetAwaiter().GetResult()
            Confirm-Check $probe.Closed 'client socket closed'
            if ($case -notin 'timeout','cancel') { Confirm-Check ($probe.Name -ceq $server) 'TLS SNI' }
        } finally { $probe.Dispose() }
    }
}

function Test-Processes {
    $node = (Get-Command node -CommandType Application | Select-Object -First 1).Source
    $parent = "$scratch/parent.cjs"
    $writer = "$scratch/writer.cjs"
    Write-Fixture $writer @'
const fs = require('node:fs');
setTimeout(() => fs.writeFileSync('report.xml', 'stale'), 3500);
if (process.platform === 'win32' && process.argv[2] === 'exit') {
    const parent = process.ppid;
    process.kill(parent, 0);
    // Record survival from the detached writer itself, only after its parent has exited.
    const watch = setInterval(() => {
        try { process.kill(parent, 0); }
        catch (error) {
            if (error.code !== 'ESRCH') throw error;
            clearInterval(watch);
            fs.writeFileSync('survived', String(process.pid));
        }
    }, 5);
    watch.unref();
}
fs.writeFileSync('writer.pid', String(process.pid));
'@
    Write-Fixture "$scratch/group.py" @'
import os, sys
os.setpgid(0, 0)
os.execv(sys.argv[1], sys.argv[1:])
'@
    Write-Fixture $parent @'
const fs = require('node:fs');
const {spawn} = require('node:child_process');
const [mode, group, writer, wrapper] = process.argv.slice(2);
if (mode === 'clean') {
    const file = fs.openSync('open-report.xml', 'w');
    fs.writeSync(file, 'x');
    if (process.platform !== 'win32' && (fs.fstatSync(file).mode & 0o077)) process.exit(5);
    fs.closeSync(file);
    process.exit(0);
}
if (mode === 'failure') process.exit(7);
const child = group === 'other-group'
    ? spawn('python3', [wrapper, process.execPath, writer], {stdio:'ignore'})
    : spawn(process.execPath, [writer, mode], {stdio:'ignore', detached:group === 'other-session', windowsHide:true});
child.unref();
const timer = setInterval(() => {
    if (mode === 'exit' && fs.existsSync('writer.pid') && fs.readFileSync('writer.pid','utf8') === String(child.pid)) {
        process.kill(child.pid, 0);
        process.exit(0);
    }
}, 10);
setTimeout(() => process.exit(8), 15000);
'@
    $clean = New-Child $node @($parent,'clean') $scratch
    Confirm-Check ((Invoke-CloudProcess $clean ([TimeSpan]::FromSeconds(5)) ([Threading.CancellationToken]::None)) -eq 0) 'clean process'
    $failed = New-Child $node @($parent,'failure') $scratch
    Confirm-Check ((Invoke-CloudProcess $failed ([TimeSpan]::FromSeconds(5)) ([Threading.CancellationToken]::None)) -eq 7) 'process exit code'
    $directories = @()
    foreach ($mode in 'exit','timeout','cancel') {
        $groups = if ($IsLinux) { 'same','other-group','other-session' }
            elseif ($mode -eq 'exit') { 'other-session' } else { 'same' }
        foreach ($group in $groups) {
            $dir = New-PrivateDirectory "$scratch/$group-$mode"
            $directories += $dir
            $start = New-Child $node @($parent,$mode,$group,$writer,"$scratch/group.py") $dir
            $timeout = [TimeSpan]::FromSeconds($(if ($mode -eq 'timeout') { 2 } else { 12 }))
            $source = [Threading.CancellationTokenSource]::new()
            try {
                if ($mode -eq 'cancel') { $source.CancelAfter(2000) }
                Confirm-Rejected "surviving child $group $mode" { Invoke-CloudProcess $start $timeout $source.Token }
                $childId = [int][IO.File]::ReadAllText("$dir/writer.pid")
                if ($IsWindows -and $mode -eq 'exit') {
                    Confirm-Check ([IO.File]::ReadAllText("$dir/survived") -ceq [string]$childId) 'writer outlived parent'
                }
                Confirm-Check ($null -eq (Get-Process -Id $childId -ErrorAction SilentlyContinue)) 'writer gone before return'
                Confirm-Check (![IO.File]::Exists("$dir/report.xml")) 'no late write before return'
                Write-Fixture "$dir/report.xml" 'second run'
            } finally { $source.Dispose() }
        }
    }
    Start-Sleep -Milliseconds 3700
    foreach ($dir in $directories) {
        Confirm-Check ([IO.File]::ReadAllText("$dir/report.xml") -ceq 'second run') 'next report unchanged'
    }
}

function Test-RunBoundary {
    # A disposable local clone lets the real source checks inspect HEAD, ignored and untracked files.
    $version = (& java -version 2>&1) -join ' '
    Confirm-Check ($LASTEXITCODE -eq 0 -and $version -match 'version "21[."]') 'JDK 21 required'
    $runtime = 21
    $repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
    $head = git -C $repo rev-parse HEAD
    $tree = Join-Path $scratch 'checkout'
    git clone --local --quiet --no-hardlinks --single-branch --no-tags -- $repo $tree
    Confirm-Check ($LASTEXITCODE -eq 0) 'local clone'
    git -C $tree remote set-url origin 'https://github.com/approok/AppRook.git'
    Confirm-Check ($LASTEXITCODE -eq 0) 'fixture origin'
    if ($IsWindows) {
        $acl = Get-Acl -LiteralPath $scratch
        Set-Acl -LiteralPath $tree -AclObject $acl
    } else { [IO.File]::SetUnixFileMode($tree, [IO.UnixFileMode]448) }
    $reports = Join-Path $tree 'providers/provider/target/surefire-reports'
    $report = Join-Path $reports 'TEST-com.approok.provider.BigQueryProviderIT.xml'
    $external = New-PrivateDirectory "$scratch/external"
    Write-Fixture "$external/keep" 'preserve'
    $journal = @{ calls=0; prepares=0; mode='normal'; nested=$false }
    function Invoke-CloudPreparation {
        $journal.prepares++
        $null = [IO.Directory]::CreateDirectory($reports)
        if ($journal.mode -eq 'replace') { Write-Fixture "$tree/pom.xml" 'changed' }
        if ($journal.mode -eq 'stale') { Write-Fixture $report (New-Report bigquery $runtime) }
        if ($journal.mode -eq 'broad') { Set-BroadAccess $reports }
        if ($journal.mode -eq 'link') {
            [IO.Directory]::Delete($reports)
            $kind = if ($IsWindows) { 'Junction' } else { 'SymbolicLink' }
            $null = New-Item -ItemType $kind -Path $reports -Target $external
        }
    }
    function Invoke-CloudJdbc {
        $journal.calls++
        Confirm-Check (![IO.File]::Exists($report)) 'old report absent before launch'
        if ($journal.mode -eq 'stale') { return 0 }
        if ($journal.mode -eq 'unknown') {
            $lost = [InvalidOperationException]::new('Supervisor lost')
            $lost.Data['ProcessesStopped'] = $false
            throw $lost
        }
        if (!$journal.nested) {
            $journal.nested = $true
            Confirm-Rejected 'second writer' { Invoke-CloudProvider bigquery $runtime $head $tree }
        }
        # Create and inspect the files in the process that inherits the Maven launch policy.
        $writer = Join-Path $scratch 'write-reports.ps1'
        Write-Fixture $writer @'
param([string] $Report)
$ErrorActionPreference = 'Stop'
$directory = [IO.Path]::GetDirectoryName($Report)
$null = [IO.Directory]::CreateDirectory($directory)
$xml = [Text.Encoding]::UTF8.GetBytes($env:FIXTURE_REPORT)
foreach ($file in $Report, "$directory/synthetic.txt", "$directory/fixture.dump") {
    $handle = [IO.File]::Open($file, 'CreateNew', 'Write', 'Read')
    try {
        $handle.WriteByte($xml[0])
        $handle.Flush()
        if ($IsWindows) {
            $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User
            $acl = [IO.FileSystemAclExtensions]::GetAccessControl($handle)
            $rules = $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
            if ($rules | Where-Object { $_.AccessControlType -eq 'Allow' -and $_.IdentityReference -ne $sid }) {
                throw 'Shared report ACL'
            }
        } elseif ([int][IO.File]::GetUnixFileMode($handle.SafeFileHandle) -band 63) {
            throw 'Shared report mode'
        }
        if ($file -eq $Report) { $handle.Write($xml, 1, $xml.Length - 1) }
    } finally { $handle.Dispose() }
}
'@
        $pwsh = (Get-Command pwsh -CommandType Application | Select-Object -First 1).Source
        $start = New-Child $pwsh @('-NoProfile','-NonInteractive','-File',$writer,$report) $scratch
        $start.Environment['FIXTURE_REPORT'] = New-Report bigquery $runtime
        $exitCode = Invoke-CloudProcess $start ([TimeSpan]::FromSeconds(15)) ([Threading.CancellationToken]::None)
        Confirm-Check ($exitCode -eq 0) 'private reports from first byte'
        return 0
    }
    foreach ($case in 'sha','untracked','ignored','dirty','normal','stale','broad','link','replace') {
        $journal.mode = $case
        $journal.calls = $journal.prepares = 0
        $candidate = $head
        $pom = [IO.File]::ReadAllBytes("$tree/pom.xml")
        switch ($case) {
            'sha' { $candidate = $sha }
            'dirty' { Write-Fixture "$tree/pom.xml" 'modified' }
            'untracked' { Write-Fixture "$tree/untracked" 'unexpected' }
            'ignored' { $null = [IO.Directory]::CreateDirectory($reports); Write-Fixture $report 'old' }
        }
        $run = { Invoke-CloudProvider bigquery $runtime $candidate $tree }
        if ($case -eq 'normal') { $null = & $run }
        else { Confirm-Rejected "source $case" $run }
        Confirm-Check ($journal.calls -eq [int]($case -in 'normal','stale')) "launch count $case"
        if ($case -in 'sha','dirty','untracked','ignored') {
            Confirm-Check ($journal.prepares -eq 0) 'source rejected before preparation'
        }
        if ($case -eq 'normal') {
            Confirm-Check ($journal.nested -and !(Test-Path -LiteralPath $report) -and
                !(Test-Path "$reports/synthetic.txt") -and !(Test-Path "$reports/fixture.dump")) 'cleanup'
        }
        [IO.File]::WriteAllBytes("$tree/pom.xml",$pom)
        [IO.File]::Delete("$tree/untracked")
        if (Test-Path -LiteralPath $reports) {
            if ($case -eq 'link') { [IO.Directory]::Delete($reports) }
            else { [IO.File]::Delete($report); [IO.Directory]::Delete($reports) }
        }
        Confirm-Check ([IO.File]::ReadAllText("$external/keep") -ceq 'preserve') 'outside tree intact'
    }
    $journal.mode = 'normal'
    $journal.calls = $journal.prepares = 0
    foreach ($values in @(@('',$runtime,$head), @('unknown',$runtime,$head), @('bigquery',17,$head),
            @('bigquery',25,$head), @('snowflake',25,$head), @('bigquery',$runtime,'abc'))) {
        Confirm-Rejected 'selection' { Invoke-CloudProvider @values -Root $tree }
        Confirm-Check ($journal.prepares -eq 0 -and $journal.calls -eq 0) 'selection rejected before preparation'
    }
    $journal.mode = 'unknown'
    $journal.calls = $journal.prepares = 0
    Confirm-Rejected 'supervisor lost' { Invoke-CloudProvider bigquery $runtime $head $tree }
    Confirm-Check ($journal.calls -eq 1) 'simulated loss after launch'
    $journal.mode = 'normal'
    Confirm-Rejected 'unsafe reuse' { Invoke-CloudProvider bigquery $runtime $head $tree }
    Confirm-Check ($journal.prepares -eq 1 -and $journal.calls -eq 1) 'persistent marker'
}

if (!(Test-Path -LiteralPath $runner -PathType Leaf)) { throw 'Missing cloud provider runner' }
if (!(Test-Path -LiteralPath $workflow -PathType Leaf)) { throw 'Missing cloud provider workflow' }
if (!$IsWindows -and !$IsLinux) { throw 'Run these checks on Windows or Linux' }
if ($MyInvocation.InvocationName -eq '.') { throw 'Run in a separate PowerShell process' }

$AuthDirectory = (Resolve-Path -LiteralPath $AuthDirectory).Path
$base = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$name = 'cloud-checks-' + [guid]::NewGuid().ToString('N')
$scratch = New-PrivateDirectory (Join-Path $base $name)
$original = @{}
try {
    foreach ($item in Get-ChildItem Env:) {
        if ($item.Name -match '^(APPROOK_IT_|SNOWFLAKE_|GOOGLE_|BIGQUERY_|GCP_|ACTIONS_|GITHUB_|CLOUDSDK_|MAVEN_ARGS|MAVEN_OPTS|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|NODE_OPTIONS)') {
            $original[$item.Name] = $item.Value
            [Environment]::SetEnvironmentVariable($item.Name, $null)
        }
    }
    . $runner
    Test-Workflow
    Test-Reports
    Test-GoogleInputs
    Test-Preflight
    Test-AuthAction
    Test-Adc
    Test-Tls
    Test-Processes
    Test-RunBoundary
    Test-Jdbc
    Write-Output "Cloud provider offline checks passed ($script:checks)"
} finally {
    foreach ($item in Get-ChildItem Env:) {
        if ($item.Name -match '^(APPROOK_IT_|SNOWFLAKE_|GOOGLE_|BIGQUERY_|GCP_|ACTIONS_|GITHUB_)') {
            [Environment]::SetEnvironmentVariable($item.Name, $null)
        }
    }
    foreach ($key in $original.Keys) { [Environment]::SetEnvironmentVariable($key, $original[$key]) }
    $target = [IO.DirectoryInfo]::new($scratch)
    if ($target.FullName -ne (Join-Path $base $name) -or $target.LinkTarget) { throw 'Unsafe scratch path' }
    Remove-Item -LiteralPath $target.FullName -Force -Recurse
}
