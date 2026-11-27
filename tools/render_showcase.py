#!/usr/bin/env python3
"""Render the portfolio's showcase stills and GIFs from the Contested Realms mod, read-only.

Run with the mod's virtualenv (it has numpy/Pillow) and point --mod at the mod checkout:

  ~/Documents/Contested\\ Realms/.venv/bin/python tools/render_showcase.py \\
      --mod ~/Documents/Contested\\ Realms --out media

Uses the mod's offline renderer (scripts/blockview), which draws Hytale .blockymodel and
.blockyanim files without a game client. Nothing is written inside the mod checkout.
"""

import argparse
import math
import sys
import time
from pathlib import Path

import numpy as np
from PIL import Image

TIERS = range(5)

# unit kind -> (model asset stem, weapon model under Common/NPC/Units, clips to show)
UNITS = {
    "Warrior": ("Warrior", "Warrior/Weapons/SwordT{t}.blockymodel", ["Walk", "Idle"]),
    "Archer": ("Archer", "Archer/Weapons/BowT{t}.blockymodel", ["CR_GateShoot", "Walk"]),
    "Mage": ("Mage", "Mage/Weapons/StaffT{t}.blockymodel", ["CR_GateCast", "Idle"]),
    "Brute": ("Brute", "Brute/Weapons/BattleaxeT{t}.blockymodel", ["CR_GateSwing_03", "CR_GateSwing_01", "Walk"]),
    "Squire": ("Squire", None, ["Walk", "Idle"]),
}
RES_MODELS = "src/main/resources/Server/Models/Intelligent/Caravans"


def setup(mod):
    sys.path.insert(0, str(Path(mod) / "scripts"))
    global assetmod, attachmod, cammod, entmod, animmod, overlay, render, output
    from blockview import assets as assetmod  # noqa: F401
    from blockview import attach as attachmod  # noqa: F401
    from blockview import camera as cammod  # noqa: F401
    from blockview import entity as entmod  # noqa: F401
    from blockview import anim as animmod  # noqa: F401
    from blockview import overlay, render, output  # noqa: F401


def corners(lo, hi):
    return np.array([[x, y, z] for x in (lo[0], hi[0]) for y in (lo[1], hi[1]) for z in (lo[2], hi[2])])


def fit_perspective(lo, hi, yaw, pitch, aspect, margin=0.96):
    """Orbit camera at the box centre, pulled back until every corner fits."""
    fov = cammod.FOV_ORBIT
    centre = (lo + hi) / 2
    pts = corners(lo, hi)
    ty = math.tan(math.radians(fov) / 2)
    tx = ty * aspect
    near, far = 0.05, 1000.0
    for _ in range(40):
        dist = (near + far) / 2
        cam = cammod.orbit_camera(centre, dist, yaw, pitch, fov)
        x, y, z = cam.to_cam(pts)
        fits = (z > 0.05).all() and (np.abs(x / z) <= tx * margin).all() and (np.abs(y / z) <= ty * margin).all()
        near, far = (near, dist) if fits else (dist, far)
    cam = cammod.orbit_camera(centre, far, yaw, pitch, fov)
    cam.aspect = aspect
    return cam


def clip_for(assets, ent, set_name):
    paths = ent.animation_paths(set_name)
    if not paths:
        return None
    p = entmod.find_file(assets, ent.asset, paths[0])
    return animmod.load(p) if p else None


def place_row(insts, gap, axis=0):
    """Feet on the ground, spaced by each model's rest size: left to right along +X (axis 0), or
    along -Z (axis 2, which reads left to right from the +X side, for long models seen side-on)."""
    x = 0.0
    other = 2 - axis
    for inst in insts:
        inst.origin = np.zeros(3)
        lo, hi = inst.bounds()
        o = np.zeros(3)
        o[1] = -lo[1]
        o[other] = -(lo[other] + hi[other]) / 2
        o[axis] = x - lo[axis] if axis == 0 else -(x + hi[axis])
        inst.origin = o
        x += (hi[axis] - lo[axis]) + gap
    return [inst.origin.copy() for inst in insts]


def frame(assets, insts, cam, size, ss):
    mesh = entmod.build_mesh(assets, insts, "textured")
    return Image.fromarray(render.Frame(mesh, cam, size[0], size[1], ss=ss, shadows=True).render())


def label_row(img, cam, insts, labels, size):
    for inst, text in zip(insts, labels):
        lo, hi = inst.bounds()
        p, z = overlay._proj(cam, [[(lo[0] + hi[0]) / 2, hi[1] + 0.25, (lo[2] + hi[2]) / 2]], img.size)
        if z[0] > 0:
            overlay.label(img, text, (int(p[0][0]) - 4 * len(text), int(p[0][1]) - 20), size=size)


def lineup(assets, ents, labels, clip_set, out_gif, out_png, title, size=(1200, 440), yaw=12.0, pitch=-7.0,
           frames=36, gap=0.7, axis=0):
    """All tiers side by side playing the same clip in step: a still (rest pose, 2x supersampled)
    and a GIF (one loop of the clip)."""
    rest = [entmod.Instance(e) for e in ents]
    origins = place_row(rest, gap, axis)
    clips = [clip_for(assets, e, clip_set) if clip_set else None for e in ents]
    dur = max([c.duration for c in clips if c] or [60])
    hold = any(c.hold for c in clips if c)
    times = np.linspace(0, dur, frames + (1 if hold else 0), endpoint=hold)
    posed = []
    for t in times:
        row = []
        for e, c, o in zip(ents, clips, origins):
            inst = entmod.Instance(e, pose=animmod.sample(c, t) if c else None)
            inst.origin = o
            row.append(inst)
        posed.append(row)
    los, his = zip(*[entmod.scene_bounds(r) for r in posed + [rest]])
    lo, hi = np.min(los, 0), np.max(his, 0)
    hi[1] += 0.35  # room for labels
    cam = fit_perspective(lo, hi, yaw, pitch, size[0] / size[1])
    fsize = max(13, size[0] // 75)
    if out_png:
        img = frame(assets, rest, cam, size, 2)
        label_row(img, cam, rest, labels, fsize)
        overlay.label(img, title, (10, 8), size=fsize + 3)
        img.save(out_png)
    if out_gif and clip_set:
        imgs = []
        for row in posed:
            img = frame(assets, row, cam, size, 1)
            label_row(img, cam, row, labels, fsize)
            overlay.label(img, "%s  ·  %s" % (title, clip_set), (10, 8), size=fsize + 3)
            imgs.append(img.convert("P", palette=Image.ADAPTIVE, colors=255))
        ms = max(20, int(round(dur / animmod.FPS * 1000 / len(imgs))))
        imgs[0].save(out_gif, save_all=True, append_images=imgs[1:], duration=ms, loop=0, optimize=True)


def turntable(assets, ent, out_gif, title, size=(520, 520), frames=48, pitch=-14.0, clip_set="Idle"):
    """One model turning a full circle while playing a clip."""
    c = clip_for(assets, ent, clip_set)
    dur = c.duration if c else 60
    insts = []
    for k in range(frames):
        t = (k / frames) * dur * max(1, round(240 / max(dur, 1)))
        inst = entmod.Instance(ent, pose=animmod.sample(c, t) if c else None)
        lo, hi = inst.bounds()
        inst.origin = np.array([-(lo[0] + hi[0]) / 2, -lo[1], -(lo[2] + hi[2]) / 2])
        insts.append(inst)
    los, his = zip(*[i.bounds() for i in insts])
    lo, hi = np.min(los, 0), np.max(his, 0)
    r = max(abs(lo[0]), abs(hi[0]), abs(lo[2]), abs(hi[2]))
    lo, hi = np.array([-r, lo[1], -r]), np.array([r, hi[1], r])
    imgs = []
    for k, inst in enumerate(insts):
        cam = fit_perspective(lo, hi, 360.0 * k / frames, pitch, size[0] / size[1], margin=0.95)
        img = frame(assets, [inst], cam, size, 1)
        overlay.label(img, title, (10, 8), size=16)
        imgs.append(img.convert("P", palette=Image.ADAPTIVE, colors=255))
    imgs[0].save(out_gif, save_all=True, append_images=imgs[1:], duration=70, loop=0, optimize=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--mod", required=True, help="Contested Realms checkout (read only)")
    ap.add_argument("--out", default="media")
    ap.add_argument("--only", nargs="*", help="unit kinds and/or Caravan to render (default all)")
    args = ap.parse_args()
    setup(args.mod)
    assets = assetmod.Assets()
    if not assets.available():
        sys.exit("vanilla reference assets not found (hytale-shared-source / HYTALE_SHARED_SOURCE)")
    out = Path(args.out)
    weapons_root = Path(args.mod) / "src/main/resources/Common/NPC/Units"
    want = set(args.only or list(UNITS) + ["Caravan"])

    for kind, (stem, weapon, clip_sets) in UNITS.items():
        if kind not in want:
            continue
        t0 = time.time()
        d = out / "units" / kind.lower()
        d.mkdir(parents=True, exist_ok=True)
        ents = []
        for t in TIERS:
            files = [str(weapons_root / weapon.format(t=t))] if weapon else []
            ents.append(attachmod.load(assets, "%sT%d" % (stem, t), files=files))
        labels = ["T%d" % t for t in TIERS]
        for i, cs in enumerate(clip_sets):
            lineup(assets, ents, labels, cs, d / ("%s-tiers-%s.gif" % (kind.lower(), cs.lower())),
                   d / ("%s-tiers.png" % kind.lower()) if i == 0 else None, "%s upgrade tiers" % kind)
        turntable(assets, ents[-1], d / ("%s-t4-turntable.gif" % kind.lower()), "%s T4" % kind,
                  clip_set="Idle")
        print("%-8s %.0fs -> %s" % (kind, time.time() - t0, d))

    if "Caravan" in want:
        t0 = time.time()
        d = out / "caravans"
        d.mkdir(parents=True, exist_ok=True)
        cargo = ["Wood3", "Crops3", "Metal2", "Meat2"]

        def caravan(n, wagon_state, loaded):
            asset = assetmod.read_json(Path(args.mod) / RES_MODELS / ("CaravanL%d.json" % n))
            sets = asset.get("RandomAttachmentSets") or {}
            pick = {"Wagon": "L%d%s" % (n, wagon_state)}
            for s, ids in sets.items():
                if s.startswith("Driver") and ("L%d" % n) in ids:
                    pick[s] = "L%d" % n
            if loaded:
                for k, res in enumerate(cargo, 1):
                    if ("L%d%s" % (n, res)) in sets.get("Cargo%d" % k, {}):
                        pick["Cargo%d" % k] = "L%d%s" % (n, res)
            return attachmod.load(assets, "CaravanL%d" % n, select=["%s=%s" % kv for kv in pick.items()])

        labels = ["Level %d" % n for n in TIERS]
        lineup(assets, [caravan(n, "Open", True) for n in TIERS], labels, None, None,
               d / "caravan-levels.png", "Caravan levels (loaded, cover open)", yaw=90.0, pitch=-10.0, gap=1.6, axis=2)
        lineup(assets, [caravan(n, "Closed", False) for n in TIERS], labels, "Walk",
               d / "caravan-levels-walk.gif", None, "Caravan levels (travelling)", yaw=90.0, pitch=-10.0,
               gap=1.6, frames=40, axis=2)
        for n in (0, 4):
            turntable(assets, caravan(n, "Open", True), d / ("caravan-l%d-turntable.gif" % n),
                      "Caravan level %d" % n, clip_set="Idle", size=(560, 460))
        print("%-8s %.0fs -> %s" % ("Caravan", time.time() - t0, d))


if __name__ == "__main__":
    main()
