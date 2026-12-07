---
doc_id: KIRA-ADR-006
title: ADR-006 外部离线插件包（.skypkg）加载器、双资产根与 Ed25519 TOFU 验签
status: Mixed
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-006：外部离线插件包（`.skypkg`）加载器、双资产根与 Ed25519 TOFU 验签

- **日期**：2026-12-05 ~ 2026-12-07
- **状态**：`Mixed`（`:plugin-loader` 与 `build-skypkg.ps1` 已 `[As-Built]`；双资产根与 Ed25519 密码学验签属 `[Approved-Target]`）

## 背景
2026-12-05 用户批准修订 `PLAN.md` §1 非目标：允许通过 `.skypkg` 离线包导入业务插件并在重启后经 `DexClassLoader` 加载，从而使 `plugin-vocab` 等高频迭代插件无需每次重打整包 APK。2026-12-07 代码审计进一步查出两处闭环缺口：(1) `KernelAssetService` 只读宿主 APK 资产导致外部包 HTML/图片不可读；(2) `SkypkgVerifier` 仅比对包内自报字符串 `signerSha256` 而未做非对称密码学验签。

## 决策
1. **保持重启挂载与静态 DEX 扫描红线 `[As-Built]`**：严禁热加载/热卸载类；严禁外部包定义宿主命名空间下的类或携带 `.so` / `AndroidManifest.xml`。
2. **补齐双资产根 `AssetRoot` `[Approved-Target]`**：`KernelAssetService` 与 WebView 拦截器统一先查外部插件只读解包目录（含 canonical 前缀防穿越），再回退宿主 `ApkAssets`。
3. **升级为强制 Ed25519 公钥签名 + TOFU 锚定 `[Approved-Target]`**：新增 `signature.bin` 非对称签名验证，首次导入明示真实公钥指纹并写入 `trust.json`，彻底阻断包替换与自报指纹伪造攻击。
