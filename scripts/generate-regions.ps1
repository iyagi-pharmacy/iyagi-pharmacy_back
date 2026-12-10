# 행정안전부 법정동코드 전체자료 ZIP에서 현존 시·군·구의 초기 SQL을 생성한다.
param(
    [Parameter(Mandatory = $true)] [string] $SourceZip,
    [string] $OutputSql
)

if (-not $OutputSql) { $OutputSql = Join-Path $PSScriptRoot '../docs/sql/regions.sql' }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $SourceZip))
try {
    $entry = $archive.Entries | Where-Object { $_.FullName -like '*.txt' } | Select-Object -First 1
    if ($null -eq $entry) { throw '법정동코드 TXT 파일이 없습니다.' }
    $reader = [IO.StreamReader]::new($entry.Open(), [Text.Encoding]::GetEncoding(949))
    try {
        $rows = [System.Collections.Generic.List[object]]::new()
        $provinceNames = @{}
        $null = $reader.ReadLine()
        while (($line = $reader.ReadLine()) -ne $null) {
            $fields = $line.Split("`t")
            if ($fields.Count -lt 3 -or $fields[2] -ne '존재' -or $fields[0] -notmatch '^\d{10}$') { continue }
            $code = $fields[0]
            if ($code.EndsWith('00000000') -or $code -eq '3611000000') {
                $provinceNames[$code.Substring(0, 2)] = $fields[1]
            }
            if ($code.EndsWith('00000') -and -not $code.EndsWith('00000000')) {
                $rows.Add([pscustomobject]@{ Code = $code.Substring(0, 5); Name = $fields[1] })
            }
        }
    } finally { $reader.Dispose() }
} finally { $archive.Dispose() }

# 세종은 시·군·구가 별도로 없어 법정동 3611000000을 선택 가능한 지역으로 유지한다.
if ($rows.Count -lt 200 -or $provinceNames.Count -lt 16 -or -not ($rows.Code -contains '11560')) {
    throw "지역 자료가 불완전합니다: 시군구=$($rows.Count), 시도=$($provinceNames.Count), 영등포=$($rows.Code -contains '11560')"
}
$sql = [System.Collections.Generic.List[string]]::new()
$sql.Add('-- 출처: 행정안전부 행정표준코드관리시스템 법정동코드 전체자료 (현존 시·군·구)')
$sql.Add('-- 생성: scripts/generate-regions.ps1 -SourceZip <다운로드한 ZIP>')
$sql.Add('CREATE TABLE IF NOT EXISTS regions (')
$sql.Add('    code CHAR(5) NOT NULL PRIMARY KEY,')
$sql.Add('    name VARCHAR(100) NOT NULL,')
$sql.Add('    province_code CHAR(2) NOT NULL,')
$sql.Add('    province_name VARCHAR(100) NOT NULL,')
$sql.Add('    INDEX idx_regions_province_code (province_code)')
$sql.Add(') ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;')
$sql.Add('')
foreach ($row in ($rows | Sort-Object Code)) {
    $province = $provinceNames[$row.Code.Substring(0, 2)]
    if (-not $province) { throw "시·도 이름을 찾을 수 없습니다: $($row.Code)" }
    $name = $row.Name.Substring($province.Length).Trim()
    if (-not $name) { $name = $province }
    $name = $name.Replace("'", "''")
    $province = $province.Replace("'", "''")
    $sql.Add("INSERT INTO regions (code, name, province_code, province_name) VALUES ('$($row.Code)', '$name', '$($row.Code.Substring(0, 2))', '$province') ON DUPLICATE KEY UPDATE name = VALUES(name), province_name = VALUES(province_name);")
}
[IO.File]::WriteAllLines([IO.Path]::GetFullPath($OutputSql), $sql, [Text.UTF8Encoding]::new($false))
Write-Output "지역 $($rows.Count)개, 시·도 $($provinceNames.Count)개 생성"
