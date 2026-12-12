#!/usr/bin/env python3
"""Turns a simulator run (sim/run.sh <dir> "" frames) into one video: for every scenario the
phone's depth view with detected obstacles, a top view of the virtual room, and what the app says.

    python3 sim/make_video.py build/sim-vid waysense_virtual_tests.mp4
"""
import csv
import glob
import math
import os
import sys

import cv2
import numpy as np

src, out = sys.argv[1], sys.argv[2]
W, H = 1080, 760
PANEL_H = 600
FONT = cv2.FONT_HERSHEY_SIMPLEX

rooms, titles, order = {}, {}, []
cur = None
for line in open(os.path.join(src, "rooms.txt")):
    line = line.rstrip("\n")
    if line.startswith("ROOM "):
        sid, title = line[5:].split(" | ", 1)
        cur = sid
        rooms[sid], titles[sid] = [], title
        order.append(sid)
    elif cur:
        name, cx, cy, cz, hx, hy, hz, yaw = line.split("|")
        rooms[cur].append((name, *map(float, (cx, cy, cz, hx, hy, hz, yaw))))

results = {}
for l in open(os.path.join(src, "report.md")):
    parts = [p.strip() for p in l.split("|")]
    if len(parts) > 4 and parts[1][:2].isdigit():
        results[parts[1][:2]] = parts[3]

colour = {"CLEAR": (90, 200, 90), "GO_LEFT": (40, 170, 250), "GO_RIGHT": (40, 170, 250), "STOP": (60, 60, 235)}


def top_view(room, steps, i, w, h):
    img = np.full((h, w, 3), 245, np.uint8)
    xs = [s["x"] for s in steps]; zs = [s["z"] for s in steps]
    cx0, cz0 = np.mean(xs), np.mean(zs) - 1.2
    scale = min(w / 5.0, h / 7.5)

    def P(x, z):
        return int(w / 2 + (x - cx0) * scale), int(h / 2 + (z - cz0) * scale)

    for name, cx, cy, cz, hx, hy, hz, yaw in room:
        if name.startswith("floor"):
            top = cy + hy
            if top < -0.01:     # lower floor (stairs / step down): darker
                shade = int(max(120, 230 + top * 80))
                c = (shade, shade, shade)
            else:
                continue
        else:
            c = (70, 70, 200) if cy + hy < 0.3 else (90, 90, 90)
            if hy * 2 < 0.8 and cy - hy > 0.3:
                c = (160, 110, 60)   # raised top (desk, seat)
        cs, sn = math.cos(yaw), math.sin(yaw)
        pts = []
        for sx, sz in ((-1, -1), (1, -1), (1, 1), (-1, 1)):
            lx, lz = sx * hx, sz * hz
            pts.append(P(cx + cs * lx - sn * lz, cz + sn * lx + cs * lz))
        cv2.fillPoly(img, [np.array(pts)], c)
    # path walked so far
    for k in range(1, i + 1):
        cv2.line(img, P(xs[k - 1], zs[k - 1]), P(xs[k], zs[k]), (180, 180, 180), 2)
    s = steps[i]
    # scanned lane: 0.7 m wide, 1.5 m ahead
    lane = [P(s["x"] - 0.35, s["z"] - 0.25), P(s["x"] + 0.35, s["z"] - 0.25),
            P(s["x"] + 0.35, s["z"] - 1.5), P(s["x"] - 0.35, s["z"] - 1.5)]
    ov = img.copy()
    cv2.fillPoly(ov, [np.array(lane)], colour.get(s["action"], (128, 128, 128)))
    img = cv2.addWeighted(ov, 0.35, img, 0.65, 0)
    cv2.circle(img, P(s["x"], s["z"]), 10, (30, 30, 30), -1)
    cv2.arrowedLine(img, P(s["x"], s["z"]), P(s["x"], s["z"] - 0.5), (30, 30, 30), 2, tipLength=0.3)
    cv2.putText(img, "top view (1 m grid)", (10, h - 12), FONT, 0.5, (120, 120, 120), 1, cv2.LINE_AA)
    for gx in range(-6, 7):
        x0 = P(gx, 0)[0]
        cv2.line(img, (x0, 0), (x0, 6), (160, 160, 160), 1)
    return img


vw = cv2.VideoWriter(out, cv2.VideoWriter_fourcc(*"mp4v"), 10, (W, H))
for sid in order:
    rows = list(csv.DictReader(open(os.path.join(src, sid + ".csv"))))
    steps = [{"x": float(r["x"]), "z": float(r["z"]), "dist": float(r["dist"]), "action": r["action"],
              "text": r["text"], "t": float(r["t"])} for r in rows]
    frames = sorted(glob.glob(os.path.join(src, sid, "d*.pgm")))
    ok = results.get(sid[:2], "?")
    # title card
    card = np.full((H, W, 3), 30, np.uint8)
    cv2.putText(card, "Virtual room test " + sid[:2], (60, 300), FONT, 1.3, (230, 230, 230), 2, cv2.LINE_AA)
    cv2.putText(card, titles[sid], (60, 370), FONT, 0.95, (200, 200, 200), 2, cv2.LINE_AA)
    cv2.putText(card, "Result: " + ok, (60, 450), FONT, 1.1, (90, 210, 90) if ok == "PASS" else (60, 60, 235), 2, cv2.LINE_AA)
    for _ in range(12):
        vw.write(card)
    for i, s in enumerate(steps):
        frame = np.full((H, W, 3), 25, np.uint8)
        if i < len(frames):
            d = cv2.imread(frames[i])  # OpenCV reads the P6 image as BGR
            holes = d.max(axis=2) == 0
            d[holes] = cv2.medianBlur(d, 5)[holes]          # fill missing depth pixels for viewing
            d = cv2.resize(d, (450, PANEL_H), interpolation=cv2.INTER_NEAREST)
            frame[20:20 + PANEL_H, 20:470] = d
        cv2.putText(frame, "phone depth view (red = obstacle, yellow = drop)", (20, 15 + PANEL_H + 25), FONT, 0.5, (170, 170, 170), 1, cv2.LINE_AA)
        frame[20:20 + PANEL_H, 490:1060] = top_view(rooms[sid], steps, i, 570, PANEL_H)
        c = colour.get(s["action"], (200, 200, 200))
        cv2.rectangle(frame, (20, 660), (1060, 740), (45, 45, 45), -1)
        cv2.putText(frame, s["text"], (40, 712), FONT, 1.2, c, 3, cv2.LINE_AA)
        dist = "" if s["dist"] < 0 else "%.1f m to it" % s["dist"]
        cv2.putText(frame, "%s   t=%.1fs %s" % (sid[3:], s["t"], dist), (640, 712), FONT, 0.6, (180, 180, 180), 1, cv2.LINE_AA)
        vw.write(frame)
    for _ in range(5):
        vw.write(frame)
vw.release()
print("wrote", out)
