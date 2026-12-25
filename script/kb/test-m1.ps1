param(
    [Parameter(Mandatory)]
    [string]$JdbcUrl,
    [Parameter(Mandatory)]
    [pscredential]$DatabaseCredential
)

$ErrorActionPreference = 'Stop'
if ($JdbcUrl -notmatch '^jdbc:postgresql://(?:localhost|127\.0\.0\.1):\d+/[^?]+$') {
    throw '请指定本机测试 PostgreSQL JDBC 地址。'
}
Push-Location (Join-Path $PSScriptRoot '../..')
try {
    $env:KB_TEST_PG_URL = $JdbcUrl
    $env:KB_TEST_PG_USER = $DatabaseCredential.UserName
    $env:KB_TEST_PG_PASSWORD = $DatabaseCredential.GetNetworkCredential().Password
    $tests = 'KbSpacePostgresTest,!KbSpacePostgresTest#benchmarkMultiSpaceSearch'
    if ($env:KB_MCP_SIMULATION -cne 'true') {
        $tests += ',!KbSpacePostgresTest#simulateKnowledgeTools'
    }
    mvn -pl yudao-module-kb -am "-Dtest=$tests" '-DskipTests=false' '-Dsurefire.failIfNoSpecifiedTests=false' test
    if ($LASTEXITCODE -ne 0) {
        throw "知识库后端验证失败，Maven 退出码为 $LASTEXITCODE"
    }
    $report = Get-Content 'yudao-module-kb/target/surefire-reports/TEST-cn.iocoder.yudao.module.kb.space.KbSpacePostgresTest.xml' -Raw
    $suite = ([xml]$report).testsuite
    if ([int]$suite.tests -eq 0 -or [int]$suite.skipped -ne 0) {
        throw '知识库 PostgreSQL 验证未完整执行。'
    }
} finally {
    Remove-Item Env:KB_TEST_PG_URL,Env:KB_TEST_PG_USER,Env:KB_TEST_PG_PASSWORD -ErrorAction SilentlyContinue
    Pop-Location
}
