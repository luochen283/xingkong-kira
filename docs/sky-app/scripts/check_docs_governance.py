#!/usr/bin/env python3
"""
kira Documentation Governance Linter (`scripts/check_docs_governance.py`)

Enforces:
1. Context size budgets:
   - `AGENTS.md` <= 4,096 bytes
   - `docs/00_INDEX.md` <= 8,192 bytes
   - `docs/plugin/PLUGIN_CONTRACT.md` <= 14,336 bytes
   - `docs/plugin/PLUGIN_RECIPES.md` <= 18,432 bytes
2. No stray root or flat `docs/*.md` files outside the governed folder taxonomy.
3. Mandatory YAML frontmatter (`doc_id`, `title`, `status`, `owner_scope`, `normative`,
   `last_verified`, `baseline_ref`) with unique `doc_id`s and valid `status` enum.
4. `Mixed` status documents must explicitly contain both `[As-Built]` and `[Approved-Target]`
   (or `[Deferred`) markers in body text.
5. Bidirectional SSOT coverage with `docs/00_INDEX.md` (zero orphan docs, zero dead registry links).
6. Relative Markdown link resolution across the entire documentation suite.
7. Deferred registry integrity in `docs/spec/PLAN.md` (`D-01`..`D-06` all present).
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

DOC_ID_RE = re.compile(
    r"^KIRA-(ROOT|INDEX|GOV|SPEC|ARCH|PLUGIN|OPS|ADR|HANDOFF|AUDIT)-[A-Z0-9_-]+$"
)
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
VALID_STATUSES = {"As-Built", "Approved-Target", "Mixed", "Deferred", "Superseded"}
VALID_SCOPES = {
    "root",
    "index",
    "governance",
    "spec",
    "arch",
    "plugin",
    "ops",
    "adr",
    "handoff",
    "audit",
}
ALLOWED_DOCS_SUBDIRS = {
    "governance",
    "spec",
    "arch",
    "plugin",
    "ops",
    "adr",
    "handoff",
    "archive",
}

SIZE_BUDGETS = {
    "AGENTS.md": 4096,
    "docs/00_INDEX.md": 8192,
    "docs/plugin/PLUGIN_CONTRACT.md": 14336,
    "docs/plugin/PLUGIN_RECIPES.md": 18432,
}

MD_LINK_RE = re.compile(r"\[[^\]]+\]\(([^)]+)\)")


def parse_frontmatter(text: str) -> tuple[dict[str, str] | None, str]:
    if not text.startswith("---\n"):
        return None, text
    end_idx = text.find("\n---\n", 4)
    if end_idx == -1:
        return None, text
    raw_fm = text[4:end_idx]
    body = text[end_idx + 5 :]
    meta: dict[str, str] = {}
    for line in raw_fm.splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if ":" not in line:
            return None, text
        k, v = line.split(":", 1)
        meta[k.strip()] = v.strip().strip('"').strip("'")
    return meta, body


def strip_fenced_code(md: str) -> str:
    return re.sub(r"```.*?```", "", md, flags=re.DOTALL)


def main() -> int:
    sky_root = Path(__file__).resolve().parent.parent
    pkg_root = sky_root.parent
    docs_root = sky_root / "docs"
    errors: list[str] = []

    if not (sky_root / "AGENTS.md").is_file():
        errors.append("Missing root AGENTS.md")
    if not (docs_root / "00_INDEX.md").is_file():
        errors.append("Missing docs/00_INDEX.md")

    # 1. Check root stray markdown/txt/html files in sky-app/
    for item in sky_root.iterdir():
        if item.is_file() and item.suffix.lower() in {".md", ".txt", ".html"}:
            if item.name not in {"AGENTS.md", "README.md"}:
                errors.append(f"Stray file in sky-app root: {item.name}")

    # 2. Check docs/ flat files and subdirectories
    if docs_root.is_dir():
        for item in docs_root.iterdir():
            if item.is_file():
                if item.name != "00_INDEX.md":
                    errors.append(
                        f"Flat file directly under docs/ is forbidden (move to taxonomy subdir): docs/{item.name}"
                    )
            elif item.is_dir():
                if item.name not in ALLOWED_DOCS_SUBDIRS:
                    errors.append(f"Unauthorized subdirectory under docs/: docs/{item.name}")

    # Collect all governed markdown files (sky-app + optional sibling audit/)
    md_files: list[Path] = sorted(sky_root.rglob("*.md"))
    audit_dir = pkg_root / "audit"
    if audit_dir.is_dir():
        md_files.extend(sorted(audit_dir.rglob("*.md")))

    # 3. Check size budgets
    for rel_str, max_bytes in SIZE_BUDGETS.items():
        target = sky_root / rel_str
        if target.is_file():
            actual = len(target.read_bytes())
            if actual > max_bytes:
                errors.append(
                    f"Size budget exceeded for {rel_str}: {actual} B > {max_bytes} B"
                )
        else:
            errors.append(f"Budgeted file missing: {rel_str}")

    # 4. Validate frontmatter, unique doc_id, status markers, and relative links
    seen_ids: dict[str, Path] = {}
    for md_path in md_files:
        text = md_path.read_text(encoding="utf-8")
        meta, body = parse_frontmatter(text)
        rel_label = (
            str(md_path.relative_to(sky_root))
            if md_path.is_relative_to(sky_root)
            else str(md_path.relative_to(pkg_root))
        )

        if meta is None:
            errors.append(f"[{rel_label}] Missing or malformed YAML frontmatter")
            continue

        required_keys = {
            "doc_id",
            "title",
            "status",
            "owner_scope",
            "normative",
            "last_verified",
            "baseline_ref",
        }
        missing = required_keys - set(meta.keys())
        if missing:
            errors.append(f"[{rel_label}] Frontmatter missing keys: {sorted(missing)}")
            continue

        doc_id = meta["doc_id"]
        if not DOC_ID_RE.match(doc_id):
            errors.append(f"[{rel_label}] Invalid doc_id format: {doc_id}")
        if doc_id in seen_ids:
            errors.append(
                f"[{rel_label}] Duplicate doc_id '{doc_id}' (already in {seen_ids[doc_id]})"
            )
        seen_ids[doc_id] = md_path

        status = meta["status"]
        if status not in VALID_STATUSES:
            errors.append(f"[{rel_label}] Invalid status '{status}'")
        if status == "Superseded" and "superseded_by" not in meta:
            errors.append(f"[{rel_label}] Status 'Superseded' requires 'superseded_by'")
        if status == "Mixed":
            has_as_built = "[As-Built" in body
            has_target_or_def = ("[Approved-Target" in body) or ("[Deferred" in body)
            if not (has_as_built and has_target_or_def):
                errors.append(
                    f"[{rel_label}] status: Mixed requires explicit '[As-Built]' and '[Approved-Target]'/'[Deferred]' markers in body"
                )

        if meta["owner_scope"] not in VALID_SCOPES:
            errors.append(f"[{rel_label}] Invalid owner_scope '{meta['owner_scope']}'")
        if meta["normative"] not in {"true", "false"}:
            errors.append(f"[{rel_label}] normative must be 'true' or 'false'")
        if not DATE_RE.match(meta["last_verified"]):
            errors.append(f"[{rel_label}] Invalid last_verified date '{meta['last_verified']}'")

        # Check relative Markdown links outside fenced code blocks
        clean_body = strip_fenced_code(body)
        for m in MD_LINK_RE.finditer(clean_body):
            raw_target = m.group(1).strip()
            if (
                not raw_target
                or raw_target.startswith("#")
                or "://" in raw_target
                or raw_target.startswith("mailto:")
            ):
                continue
            link_path_str = raw_target.split("#", 1)[0]
            if not link_path_str:
                continue
            resolved = (md_path.parent / link_path_str).resolve()
            if not resolved.exists():
                errors.append(
                    f"[{rel_label}] Broken relative link '{raw_target}' -> {resolved}"
                )

    # 5. Bidirectional SSOT check on docs/00_INDEX.md
    index_file = docs_root / "00_INDEX.md"
    if index_file.is_file():
        index_body = strip_fenced_code(index_file.read_text(encoding="utf-8"))
        indexed_paths: set[Path] = {index_file.resolve()}
        for m in MD_LINK_RE.finditer(index_body):
            raw_target = m.group(1).strip().split("#", 1)[0]
            if not raw_target or "://" in raw_target:
                continue
            resolved = (index_file.parent / raw_target).resolve()
            if resolved.is_file():
                indexed_paths.add(resolved)

        for md_path in md_files:
            # Archive files may be listed by archive index if used later; all active docs must be in 00_INDEX.md
            if "docs/archive/" in md_path.as_posix():
                continue
            if md_path.resolve() not in indexed_paths:
                errors.append(
                    f"Orphan document not registered in docs/00_INDEX.md: {md_path}"
                )

    # 6. Verify Deferred Registry integrity in docs/spec/PLAN.md
    plan_file = docs_root / "spec" / "PLAN.md"
    if plan_file.is_file():
        plan_text = plan_file.read_text(encoding="utf-8")
        for d_id in ("D-01", "D-02", "D-03", "D-04", "D-05", "D-06"):
            if f"| {d_id} |" not in plan_text:
                errors.append(f"[docs/spec/PLAN.md] Missing deferred registry row for {d_id}")
        if ".skypkg" not in plan_text:
            errors.append("[docs/spec/PLAN.md] Regression detected: missing 2026-12-05 .skypkg Non-Goal revision")
        if "| D-04 | 音频播放 | `[进行中]` |" not in plan_text:
            errors.append("[docs/spec/PLAN.md] Regression detected: D-04 must be `[进行中]`")

    if errors:
        print(f"❌ Documentation Governance Check FAILED ({len(errors)} error(s)):")
        for err in errors:
            print(f"  - {err}")
        return 1

    print(f"✅ Documentation Governance Check PASSED ({len(md_files)} governed files verified, 0 errors).")
    for rel_str, max_bytes in SIZE_BUDGETS.items():
        actual = len((sky_root / rel_str).read_bytes())
        print(f"   • Budget OK: {rel_str} = {actual} / {max_bytes} B ({actual * 100 // max_bytes}%)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
