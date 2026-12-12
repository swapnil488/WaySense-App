#!/usr/bin/env python3
"""Turns a simulator run (sim/run.sh <dir> "" frames) into one video: for every scenario the
phone's depth view with detected obstacles, a top view of the virtual place (people move, the
walked path is drawn), and what the app says.

    python3 sim/make_video.py build/sim-vid out.mp4 [scenario-filter ...]
"""
import csv
import glob
import math
import os
import sys

import cv2
import numpy as np

src, out = sys.argv[1], sys.argv[2]
only = sys.argv[3:]
W, H = 1080, 760
PANEL_H = 600
FONT = cv2.FONT_HERSHEY_SIMPLEX

rooms, info, order = {}, {}, []
cur = None
for line in open(os.path.join(src, "rooms.txt")):
    line = line.rstrip("\n")
    if line.startswith("ROOM "):
        parts = [p.strip() for p in line[5:].split(" | ")]
        cur = parts[0]
        goal = None
        if len(parts) > 4 and parts[4].startswith("goal"):
            g = parts[4].split()
            goal = (float(g[1]), float(g[2]))
        info[cur] = {"cat": parts[1], "title": parts[2], "verdict": parts[3], "goal": goal}
        rooms[cur] = []
        order.append(cur)
    elif cur:
        rooms[cur].append(line.split("|"))

COL = {"CLEAR": (90, 200, 90), "GO_LEFT": (40, 170, 250), "GO_RIGHT": (40, 170, 250),
       "CAUTION": (40, 200, 255), "STOP": (60, 60, 235)}


def top_view(sid, steps, i, w, h):
    img = np.full((h, w, 3), 245, np.uint8)
    s = steps[i]
    xs = [p["x"] for p in steps]; zs = [p["z"] for p in steps]
    cx0 = (min(xs) + max(xs)) / 2
    cz0 = s["z"] - 1.6
    scale = min(w / 6.0, h / 8.0)

    def P(x, z):
        return int(w / 2 + (x - cx0) * scale), int(h / 2 + (z - cz0) * scale)

    t = s["t"]
    for f in rooms[sid]:
        kind = f[0]
        vx, vz, t0, dur = (float(v) for v in f[-4:])
        mt = max(0.0, min(dur, t - t0))
        if kind == "box":
            cx, cy, cz, hx, hy, hz, yaw, pitch = (float(v) for v in f[2:10])
            walk, seen = f[10] == "true", f[11] == "true"
            cx += vx * mt; cz += vz * mt
            top = cy + hy
            if walk:
                if abs(top) < 0.01 and pitch == 0:
                    continue
                shade = int(max(110, min(235, 215 + top * 90)))
                c = (shade, shade, shade) if top < 0 else (200, 225, 200)
            elif not seen:
                c = (230, 200, 120)          # glass
            elif cy - hy > 0.3:
                c = (160, 110, 60)           # raised (desk top, sign, branch)
            elif top < 0.5:
                c = (70, 70, 200)            # low
            else:
                c = (90, 90, 90)
            cs, sn = math.cos(yaw), math.sin(yaw)
            hzp = hz * math.cos(pitch)
            pts = []
            for sx, sz in ((-1, -1), (1, -1), (1, 1), (-1, 1)):
                lx, lz = sx * hx, sz * hzp
                pts.append(P(cx + cs * lx - sn * lz, cz + sn * lx + cs * lz))
            cv2.fillPoly(img, [np.array(pts)], c)
        elif kind == "cyl":
            name = f[1]
            cx, cz, r, y0, y1 = (float(v) for v in f[2:7])
            cx += vx * mt; cz += vz * mt
            c = (60, 120, 220) if "person" in name or "cyclist" in name else (90, 90, 90)
            if y0 > 0.3:
                c = (160, 110, 60)
            cv2.circle(img, P(cx, cz), max(2, int(r * scale)), c, -1)
    g = info[sid]["goal"]
    if g:
        cv2.drawMarker(img, P(*g), (0, 160, 0), cv2.MARKER_STAR, 22, 2)
    for k in range(1, i + 1):
        cv2.line(img, P(xs[k - 1], zs[k - 1]), P(xs[k], zs[k]), (175, 175, 175), 2)
    yaw = math.radians(s["yaw"])
    fx, fz = math.sin(yaw), -math.cos(yaw)
    rx, rz = math.cos(yaw), math.sin(yaw)
    lane = []
    for a, l in ((0.25, -0.35), (0.25, 0.35), (1.5, 0.35), (1.5, -0.35)):
        lane.append(P(s["x"] + fx * a + rx * l, s["z"] + fz * a + rz * l))
    ov = img.copy()
    cv2.fillPoly(ov, [np.array(lane)], COL.get(s["action"], (128, 128, 128)))
    img = cv2.addWeighted(ov, 0.35, img, 0.65, 0)
    cv2.circle(img, P(s["x"], s["z"]), int(0.22 * scale), (30, 30, 30), -1)
    cv2.arrowedLine(img, P(s["x"], s["z"]), P(s["x"] + fx * 0.6, s["z"] + fz * 0.6), (255, 255, 255), 2, tipLength=0.35)
    cv2.putText(img, "top view", (10, h - 12), FONT, 0.5, (120, 120, 120), 1, cv2.LINE_AA)
    return img


vw = cv2.VideoWriter(out, cv2.VideoWriter_fourcc(*"mp4v"), 10, (W, H))
for sid in order:
    if only and not any(o in sid for o in only):
        continue
    rows = list(csv.DictReader(open(os.path.join(src, sid + ".csv"))))
    if not rows:
        continue
    steps = [{"x": float(r["x"]), "z": float(r["z"]), "yaw": float(r["yaw"]), "dist": float(r["dist"]),
              "action": r["action"], "text": r["text"], "t": float(r["t"])} for r in rows]
    frames = sorted(glob.glob(os.path.join(src, sid, "d*.pgm")))
    v = info[sid]["verdict"]
    card = np.full((H, W, 3), 30, np.uint8)
    cv2.putText(card, info[sid]["cat"], (60, 250), FONT, 1.0, (170, 170, 170), 2, cv2.LINE_AA)
    cv2.putText(card, sid.split("_")[0] + "  " + info[sid]["title"], (60, 320), FONT, 0.85, (235, 235, 235), 2, cv2.LINE_AA)
    good = v in ("PASS", "LIMIT-OK")
    label = {"PASS": "PASS", "FAIL": "FAIL", "LIMIT": "KNOWN LIMIT (cannot detect)", "LIMIT-OK": "KNOWN LIMIT (handled here)"}.get(v, v)
    cv2.putText(card, label, (60, 400), FONT, 1.1, (90, 210, 90) if good else ((40, 170, 250) if v == "LIMIT" else (60, 60, 235)), 2, cv2.LINE_AA)
    for _ in range(10):
        vw.write(card)
    frame = card
    for i, s in enumerate(steps):
        frame = np.full((H, W, 3), 25, np.uint8)
        if i < len(frames):
            d = cv2.imread(frames[i])
            holes = d.max(axis=2) == 0
            d[holes] = cv2.medianBlur(d, 5)[holes]
            d = cv2.resize(d, (450, PANEL_H), interpolation=cv2.INTER_NEAREST)
            frame[20:20 + PANEL_H, 20:470] = d
        cv2.putText(frame, "phone depth view (red = obstacle, yellow = drop)", (20, 15 + PANEL_H + 25), FONT, 0.5, (170, 170, 170), 1, cv2.LINE_AA)
        frame[20:20 + PANEL_H, 490:1060] = top_view(sid, steps, i, 570, PANEL_H)
        cv2.rectangle(frame, (20, 660), (1060, 740), (45, 45, 45), -1)
        cv2.putText(frame, s["text"], (40, 712), FONT, 1.15, COL.get(s["action"], (200, 200, 200)), 3, cv2.LINE_AA)
        extra = "" if s["dist"] < 0 or s["dist"] > 50 else "  %.1f m to it" % s["dist"]
        cv2.putText(frame, "%s  t=%.1fs%s" % (sid.split("_")[0], s["t"], extra), (720, 712), FONT, 0.55, (180, 180, 180), 1, cv2.LINE_AA)
        vw.write(frame)
    for _ in range(4):
        vw.write(frame)
vw.release()
print("wrote", out)
