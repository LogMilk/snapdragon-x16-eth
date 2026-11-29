# libxposed API 102 (compile-only)

The module is built against the **libxposed API 102** — the modern Xposed module API shipped by
LSPosed 2.x (`io.github.libxposed:api:102.0.0`). Nothing in this directory is packaged into the
APK: LSPosed provides these classes at runtime inside the injected process, exactly like the
framework's own `android.*` classes.

| File | Purpose |
|---|---|
| `api-102.0.0-classes.jar` | `classes.jar` extracted from `api-102.0.0.aar`; the actual compile classpath |
| `api-102.0.0.aar` | upstream Gradle artifact (kept for provenance / re-extraction) |
| `api-102.0.0.pom` | upstream POM (group, version, Apache-2.0 license) |

## Regenerating `api-102.0.0-classes.jar`

```powershell
# 1. download (Maven Central)
#    https://repo.maven.apache.org/maven2/io/github/libxposed/api/102.0.0/api-102.0.0.aar
# 2. the AAR is a zip; extract classes.jar from it
$zip = [System.IO.Compression.ZipFile]::OpenRead("libs\api-102.0.0.aar")
$entry = $zip.Entries | Where-Object FullName -eq "classes.jar"
[System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, "libs\api-102.0.0-classes.jar", $true)
$zip.Dispose()
```

`classes.jar` is **Java 17 bytecode** (class file major version 61), which is why `build.bat`
compiles the `xposed/` sources with `--release 17` in a separate `javac` pass.

## License

libxposed API is licensed under the **Apache License 2.0**
(<https://github.com/libxposed/api>). The upstream license text applies to the files in this
directory; the app's own source remains MIT (see the repository `LICENSE`).
