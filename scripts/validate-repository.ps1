param()

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$requiredDirectories = @(
    "backend",
    "frontend",
    "contracts",
    "docs\requirements",
    "docs\architecture",
    "docs\migration",
    "scripts",
    ".github",
    ".vscode"
)

$requiredFiles = @(
    "README.md",
    ".gitignore",
    ".github\copilot-instructions.md",
    ".vscode\settings.json",
    ".vscode\extensions.json",
    "docs\requirements\PROJECT_REQUIREMENTS.md",
    "docs\architecture\ARCHITECTURE.md",
    "docs\architecture\ENGINEERING_STANDARDS.md",
    "docs\architecture\DECISIONS.md",
    "docs\migration\PYTHON_REFERENCE.md",
    "scripts\validate-repository.ps1"
)

$failures = @()

foreach ($directory in $requiredDirectories) {
    if (-not (Test-Path -LiteralPath $directory -PathType Container)) {
        $failures += "Missing directory: $directory"
    }
}

foreach ($file in $requiredFiles) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        $failures += "Missing file: $file"
    }
}

if (-not (Test-Path -LiteralPath ".git" -PathType Container)) {
    $failures += "Git repository is not initialized"
}

if ($failures.Count -gt 0) {
    $failures | ForEach-Object { Write-Error $_ }
    exit 1
}

Write-Host "InvestIQ repository foundation validation passed."
