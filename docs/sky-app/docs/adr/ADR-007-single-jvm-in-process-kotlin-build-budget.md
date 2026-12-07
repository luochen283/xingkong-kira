---
doc_id: KIRA-ADR-007
title: ADR-007 单 JVM Kotlin 进程内编译（in-process）与 ReservedCodeCacheSize 内存预算锁定
status: As-Built
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-007：单 JVM `in-process` 编译与 `ReservedCodeCacheSize` 预算锁定

- **日期**：2026-12-01（`BUILD_MEMORY.md`）
- **状态**：`[As-Built]` 已在 `gradle.properties` 生效

## 背景
早期构建在 2 GiB 容器中因同时启动 Gradle Daemon（~1.4 GB）与 Kotlin Daemon（~0.77 GB）频繁被 OOM Killer 强杀；而某次尝试将 `-XX:ReservedCodeCacheSize` 压低至 `64m` 又直接导致进程内 Android Lint 耗尽 JIT 适配器空间抛出 `VirtualMachineError`（`MissingClassDetector` 崩溃）；此外旧版 `AGENTS.md` 曾误写 `pgrep -f java | xargs kill` 导致误杀容器环境进程。

## 决策
1. 在 `gradle.properties` 锁定 `kotlin.compiler.execution.strategy=in-process`、`org.gradle.parallel=false`、`org.gradle.workers.max=1` 与 `-XX:+UseSerialGC`，将双 JVM 峰值合并收敛为单 JVM。
2. 默认档（4 GiB 开发机）设为 `-Xmx1600m -XX:MaxMetaspaceSize=768m -XX:ReservedCodeCacheSize=192m`；2 GiB 容器通过命令行覆盖 `-Xmx960m -XX:MaxMetaspaceSize=544m -XX:ReservedCodeCacheSize=160m`（严禁低于 `160m`）。
3. 永久废除粗暴 `kill java` 指令，清理守护进程统一使用 `./gradlew --stop` 或 `--no-daemon`。
