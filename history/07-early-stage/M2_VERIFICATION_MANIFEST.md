# M2 阶段归档清单：安全与存储（2026-11-21）

- **包名与版本**：`dev.planetarium.sky` · `versionCode=3` · `versionName=0.3.0-m2`（`compileSdk=37.2`, `targetSdk=37`, `minSdk=28`）
- **Git 提交链**：`5ec8373` (M0) -> `146547d` (M1) -> `319ceb6` (M2)
- **统一签名证书 SHA-256（M1 可直接无缝覆盖升级至 M2）**：`25dfcb6b357f1132098362fbc02241f87d6dd71afa0b6fe67dc6fc09edc46fef`
- **APK 校验值**：
  - `planetarium-sky-m1-release-signed.apk`（`2.3 MB`）：`9727662550298596494f0515110761f678fab9df97a1487a5912c671bc3a5f51`
  - `planetarium-sky-m2-release-signed.apk`（`8.5 MB`）：`16d722d267a781adfd3ad404317148190a1965be0e2e3a0025e1bfa36614ad91`
- **构建与安全校验**：
  - `gitleaks git` & `gitleaks dir`：0 泄漏
  - `testDebugUnitTest` & `deferredReport`：全量通过
  - `:app:lintVitalRelease`：0 Error 通过
  - `checkReleaseNativeLib16KbAlignment`：`libsqlcipher.so`、`libdatastore_shared_counter.so`、`libandroidx.graphics.path.so` 全部满足 `zipalign -c -P 16 4` 与 ELF64 `PT_LOAD` `p_align = 16384`
  - `checkReleaseMergedManifestSecurity`：`INTERNET` 权限已剥离，`allowBackup="false"`，`FileProvider` `exported="false"`，`exported-allowlist.txt` 零新增
