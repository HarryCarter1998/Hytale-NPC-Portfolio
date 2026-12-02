#!/usr/bin/env python3
"""Copy the NPC files out of the Contested Realms mod into this portfolio, read-only.

  python3 tools/export_npc_files.py --mod ~/Documents/Contested\\ Realms

Re-run it after changing NPCs in the mod: it replaces npc-pack/ and java/ wholesale and writes
npc-pack/MANIFEST.md (every file, its size, and which roles need the mod's Java components).
"""

import argparse
import json
import re
import shutil
from pathlib import Path

RES = "src/main/resources"

# (source under the mod, destination under this repo)
COPY = [
    # behaviour: roles, templates, components, attitudes, groups
    (f"{RES}/Server/NPC", "npc-pack/Server/NPC"),
    # NPC attacks and the interactions NPCs use
    (f"{RES}/Server/Item/Interactions/NPCs", "npc-pack/Server/Item/Interactions/NPCs"),
    (f"{RES}/Server/Item/RootInteractions/NPCs", "npc-pack/Server/Item/RootInteractions/NPCs"),
    (f"{RES}/Server/Item/Interactions/Weapons", "npc-pack/Server/Item/Interactions/Weapons"),
    (f"{RES}/Server/Item/RootInteractions/Weapons", "npc-pack/Server/Item/RootInteractions/Weapons"),
    (f"{RES}/Server/Item/Items/Weapons", "npc-pack/Server/Item/Items/Weapons"),
    # appearance: model assets (animation sets, attachments, hitboxes, tier variants)
    (f"{RES}/Server/Models", "npc-pack/Server/Models"),
    # models, textures and clips (Blockbench-openable).
    # Excluded: Common/NPC/Beast, Wildlife, Livestock (third-party mount models, no longer used;
    # mounts reuse the caravan animals under Caravans/Animals), Common/NPC/Stables (StableGoat),
    # and Common/NPC/Elemental (Golem_Crystal).
    (f"{RES}/Common/NPC/Units", "npc-pack/Common/NPC/Units"),
    (f"{RES}/Common/NPC/ArmorStand", "npc-pack/Common/NPC/ArmorStand"),
    (f"{RES}/Common/NPC/Caravans/Animals", "npc-pack/Common/NPC/Caravans/Animals"),
    (f"{RES}/Common/NPC/Caravans/Drivers", "npc-pack/Common/NPC/Caravans/Drivers"),
    # the Java side: custom sensors, body motions, motion controllers and dynamic voxel pathfinding
    ("src/main/java/npc", "java/npc"),
    ("src/main/java/util/pathfinding", "java/pathfinding"),
]
DOCS = [
    ("docs/combat-behaviour.md", "docs/combat-behaviour.md"),
    ("docs/npc-clan-ai.md", "docs/npc-clan-ai.md"),
    ("docs/performance-audit-results.md", "docs/performance-audit-results.md"),
]
SKIP_SUFFIXES = {".bak", ".orig", ".tmp"}
# Subpaths (relative to destination root) to exclude from the portfolio export.
SKIP_DEST_PREFIXES = (
    "npc-pack/Server/NPC/Roles/Stables/",
    "npc-pack/Server/Models/Stables/",
)


def custom_types(mod: Path) -> list[str]:
    """Component type names the mod registers with NPCPlugin (Java-backed JSON types)."""
    src = (mod / "src/main/java/ContestedRealmsPlugin.java").read_text(encoding="utf-8")
    return sorted(set(re.findall(r'registerCoreComponentType\("([A-Za-z_]+)"', src)))


def copy_tree(src: Path, dst: Path, repo: Path) -> int:
    n = 0
    for f in sorted(src.rglob("*")):
        if f.is_file() and f.suffix not in SKIP_SUFFIXES and not f.name.startswith("."):
            out = dst / f.relative_to(src)
            rel = out.relative_to(repo).as_posix()
            if any(rel.startswith(p) for p in SKIP_DEST_PREFIXES):
                continue
            out.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(f, out)
            n += 1
    return n


def role_report(repo: Path, types: list[str]) -> list[str]:
    roles = sorted((repo / "npc-pack/Server/NPC/Roles").rglob("*.json"))
    pat = re.compile(r'"Type"\s*:\s*"(%s)"' % "|".join(types))
    by_name = {r.stem: r for r in roles}
    direct = {r.stem: sorted(set(pat.findall(r.read_text(encoding="utf-8-sig")))) for r in roles}

    def parent(r):
        try:
            d = json.loads(r.read_text(encoding="utf-8-sig"))
        except ValueError:
            return None
        return d.get("Reference") if d.get("Type") == "Variant" else None

    lines = ["| Role | Lines | Inherits | Java-backed types (own or inherited) |", "|---|---|---|---|"]
    for r in roles:
        chain, p, seen = [], parent(r), set()
        need = set(direct[r.stem])
        while p and p in by_name and p not in seen:
            seen.add(p)
            chain.append(p)
            need |= set(direct[p])
            p = parent(by_name[p])
        rel = r.relative_to(repo / "npc-pack/Server/NPC/Roles").as_posix()
        n = len(r.read_text(encoding="utf-8-sig").splitlines())
        lines.append("| `%s` | %d | %s | %s |" % (rel, n, " → ".join(chain) or "—",
                                                 ", ".join("`%s`" % t for t in sorted(need)) or "none (pure JSON)"))
    return lines


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--mod", required=True, help="Contested Realms checkout (read only)")
    args = ap.parse_args()
    mod = Path(args.mod).expanduser().resolve()
    repo = Path(__file__).resolve().parents[1]
    for top in ("npc-pack", "java"):
        shutil.rmtree(repo / top, ignore_errors=True)
    counts = []
    for s, d in COPY:
        n = copy_tree(mod / s, repo / d, repo)
        counts.append((d, n))
        print("%-55s %4d files" % (d, n))
    for s, d in DOCS:
        (repo / d).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(mod / s, repo / d)
    types = custom_types(mod)
    manifest = ["# NPC pack manifest", "",
                "Generated by `tools/export_npc_files.py` from the Contested Realms mod.", "",
                "## Folders", "", "| Folder | Files |", "|---|---|"]
    manifest += ["| `%s` | %d |" % c for c in counts]
    manifest += ["", "## Java-backed component types", "",
                 "Registered by the mod with `NPCPlugin.registerCoreComponentType` "
                 "(source in `java/npc/` and `java/npc/builders/`):", ""]
    manifest += ["- `%s`" % t for t in types]
    manifest += ["", "## Roles", ""] + role_report(repo, types)
    (repo / "npc-pack/MANIFEST.md").write_text("\n".join(manifest) + "\n", encoding="utf-8")
    print("manifest: npc-pack/MANIFEST.md")


if __name__ == "__main__":
    main()
