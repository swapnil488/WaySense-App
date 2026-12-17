#!/usr/bin/env python3
"""Turns an Indoor-mode recording (IndoorSim video <dir>) into one video: for every test the
phone's depth view, a top view of the whole virtual flat with the recorded routes, rooms,
wall markers, the route the app planned and the path walked, what the app says, obstacle
warnings and the belt's left/right nudges.

    python3 sim/make_indoor_video.py build/indoor-vid out.mp4
"""
import csv
import math
import os
import sys

import cv2
import numpy as np

src, out = sys.argv[1], sys.argv[2]
W, H, FPS = 1280, 720, 10
FONT = cv2.FONT_HERSHEY_SIMPLEX
X0, X1, Z0, Z1 = -1.6, 9.9, -9.9, 1.6          # flat bounds (m); screen up = -z
TV_X, TV_Y, TV_S = 350, 20, 560                 # top view box
S = TV_S / max(X1 - X0, Z1 - Z0)
COL = {"CLEAR": (90, 200, 90), "GO_LEFT": (40, 170, 250), "GO_RIGHT": (40, 170, 250),
       "CAUTION": (40, 200, 255), "STOP": (60, 60, 235)}


def P(x, z):
    return int(TV_X + (x - X0) * S), int(TV_Y + (z - Z0) * S)


def text(img, s, org, scale, col, th=1):
    cv2.putText(img, s, org, FONT, scale, col, th, cv2.LINE_AA)


def wrap(s, width):
    words, lines, cur = s.split(), [], ""
    for w in words:
        if len(cur) + len(w) + 1 > width:
            lines.append(cur)
            cur = w
        else:
            cur = (cur + " " + w).strip()
    if cur:
        lines.append(cur)
    return lines


def load(d):
    m = {"shapes": [], "places": [], "paths": [], "markers": [], "routes": [], "said": []}
    for line in open(os.path.join(d, "meta.txt")):
        line = line.rstrip("\n")
        tag, _, rest = line.partition(" ")
        if tag == "SHAPE":
            m["shapes"].append(rest.split("|"))
        elif tag == "PLACE":
            n, x, z = rest.split("|")
            m["places"].append((n, float(x), float(z)))
        elif tag == "PATH":
            v = [float(a) for a in rest.split()]
            m["paths"].append(list(zip(v[0::2], v[1::2])))
        elif tag == "MARKER":
            k, x, z, nx, nz = rest.split()
            m["markers"].append((int(k), float(x), float(z), float(nx), float(nz)))
        elif tag == "ROUTE":
            v = rest.split()
            pts = [float(a) for a in v[2:]]
            m["routes"].append((int(v[0]), float(v[1]), list(zip(pts[0::2], pts[1::2]))))
        elif tag == "GOAL":
            n, x, z = rest.split("|")
            m["goal"] = (n, float(x), float(z))
        elif tag == "SAID":
            t, s = rest.split("|", 1)
            m["said"].append((float(t), s))
        elif tag == "END":
            m["end"] = rest.split("|", 1)[1]
    m["rows"] = list(csv.DictReader(open(os.path.join(d, "frames.csv"))))
    return m


def base_map(m):
    """Static layer: floor, furniture, walls, recorded routes, places, markers."""
    img = np.full((TV_S, TV_S, 3), 238, np.uint8)
    full = np.zeros((H, W, 3), np.uint8)
    full[TV_Y:TV_Y + TV_S, TV_X:TV_X + TV_S] = img
    for f in m["shapes"]:
        if f[0] == "box":
            cx, cy, cz, hx, hy, hz, yaw, pitch = (float(v) for v in f[2:10])
            walk = f[10] == "true"
            if walk:
                continue
            top = cy + hy
            if "wall" in f[1]:
                c = (70, 70, 70)
            elif cy - hy > 0.3:
                c = (150, 120, 90)            # table tops etc.
            elif top < 0.6:
                c = (95, 95, 190)             # low furniture
            else:
                c = (120, 120, 120)
            cs, sn = math.cos(yaw), math.sin(yaw)
            pts = [P(cx + cs * a * hx - sn * b * hz, cz + sn * a * hx + cs * b * hz) for a, b in ((-1, -1), (1, -1), (1, 1), (-1, 1))]
            cv2.fillPoly(full, [np.array(pts)], c, cv2.LINE_AA)
        elif f[0] == "cyl":
            cx, cz, r = (float(v) for v in f[2:5])
            cv2.circle(full, P(cx, cz), max(2, int(r * S)), (120, 120, 120), -1, cv2.LINE_AA)
    for path in m["paths"]:
        cv2.polylines(full, [np.array([P(x, z) for x, z in path])], False, (225, 190, 140), 3, cv2.LINE_AA)
    for k, x, z, nx, nz in m["markers"]:
        cx, cy = P(x, z)
        cv2.rectangle(full, (cx - 7, cy - 7), (cx + 7, cy + 7), (0, 140, 255), -1)
        text(full, str(k), (cx - 4, cy + 5), 0.4, (255, 255, 255), 1)
    for n, x, z in m["places"]:
        cx, cy = P(x, z)
        cv2.circle(full, (cx, cy), 6, (60, 150, 60), -1, cv2.LINE_AA)
        text(full, n, (cx + 8, cy - 6), 0.5, (40, 110, 40), 1)
    return full


def card(lines, sub=None, col=(235, 235, 235)):
    img = np.full((H, W, 3), 30, np.uint8)
    y = 230
    for i, s in enumerate(lines):
        text(img, s, (80, y), 1.0 if i == 0 else 0.75, col if i == 0 else (215, 215, 215), 2 if i == 0 else 1)
        y += 60 if i == 0 else 40
    if sub:
        text(img, sub[0], (80, y + 30), 0.95, sub[1], 2)
    return img


def legend(img):
    x, y = 935, 40
    text(img, "Legend", (x, y), 0.55, (210, 210, 210), 1)
    items = [((225, 190, 140), "recorded routes (helper walk)"), ((230, 120, 30), "route the app planned"),
             ((150, 150, 150), "path walked"), ((60, 150, 60), "saved place"), ((0, 140, 255), "wall marker")]
    for i, (c, s) in enumerate(items):
        cv2.line(img, (x, y + 25 + i * 24), (x + 28, y + 25 + i * 24), c, 5)
        text(img, s, (x + 38, y + 30 + i * 24), 0.45, (200, 200, 200), 1)


vw_path = out + ".raw.avi"
vw = cv2.VideoWriter(vw_path, cv2.VideoWriter_fourcc(*"MJPG"), FPS, (W, H))
tests = [l.rstrip("\n").split("|") for l in open(os.path.join(src, "tests.txt"))]


def hold(img, n):
    for _ in range(n):
        vw.write(img)


hold(card(["WaySense Indoor mode - virtual flat tests",
           "A sighted helper recorded two routes once and named the rooms.",
           "Then a blind user is guided who only hears the app and feels the belt.",
           "ARCore-like drift, a new session must find a wall marker, obstacle detection runs on depth.",
           "Strict rule: any body contact with a wall or furniture fails the run."]), 40)

for tid, title, ok, n, seed, verdict in tests:
    d = os.path.join(src, tid)
    m = load(d)
    good = verdict == "PASS"
    hold(card([tid.split("_")[0] + "   " + title,
               "Passed in %s of %s virtual runs. Showing run %s." % (ok, n, seed)],
              ("PASS" if good else "FAIL: " + verdict, (90, 210, 90) if good else (60, 60, 235))), 22)
    bg = base_map(m)
    legend(bg)
    g = m.get("goal")
    if g:
        cv2.drawMarker(bg, P(g[1], g[2]), (0, 170, 0), cv2.MARKER_STAR, 26, 2, cv2.LINE_AA)
    rows = m["rows"]
    walked, said, obstacle, nudge_until, nudge_dir = [], m["said"], ("", -1.0, "CLEAR"), -1.0, 0
    frame = bg
    for r in rows:
        t = float(r["t"]); x = float(r["x"]); z = float(r["z"]); yaw = float(r["yaw"])
        walked.append(P(x, z))
        frame = bg.copy()
        route = [rt for rt in m["routes"] if rt[0] == int(r["route"])]
        if route:
            cv2.polylines(frame, [np.array([P(a, b) for a, b in route[0][2]])], False, (230, 120, 30), 3, cv2.LINE_AA)
        if len(walked) > 1:
            cv2.polylines(frame, [np.array(walked)], False, (150, 150, 150), 2, cv2.LINE_AA)
        # user, lane coloured by the obstacle advice, heading
        yr = math.radians(yaw)
        fx, fz, rx, rz = math.sin(yr), -math.cos(yr), math.cos(yr), math.sin(yr)
        lane = [P(x + fx * a + rx * l, z + fz * a + rz * l) for a, l in ((0.25, -0.35), (0.25, 0.35), (1.5, 0.35), (1.5, -0.35))]
        ov = frame.copy()
        cv2.fillPoly(ov, [np.array(lane)], COL.get(r["action"], (128, 128, 128)))
        frame = cv2.addWeighted(ov, 0.35, frame, 0.65, 0)
        cv2.circle(frame, P(x, z), int(0.22 * S), (30, 30, 30), -1, cv2.LINE_AA)
        cv2.arrowedLine(frame, P(x, z), P(x + fx * 0.6, z + fz * 0.6), (255, 255, 255), 2, cv2.LINE_AA, tipLength=0.35)
        if int(r["nudge"]) != 0:
            nudge_until, nudge_dir = t + 0.6, int(r["nudge"])
        if t < nudge_until:                     # belt pulse on that side
            px, pz = x + rx * 0.45 * nudge_dir, z + rz * 0.45 * nudge_dir
            cv2.circle(frame, P(px, pz), 9, (200, 60, 200), -1, cv2.LINE_AA)
        # depth view
        dp = os.path.join(d, "d", "d%04d.pgm" % int(r["f"]))
        if os.path.exists(dp):
            dimg = cv2.imread(dp)
            holes = dimg.max(axis=2) == 0
            dimg[holes] = cv2.medianBlur(dimg, 5)[holes]
            frame[20:420, 20:320] = cv2.resize(dimg, (300, 400), interpolation=cv2.INTER_NEAREST)
        text(frame, "phone depth view", (20, 440), 0.5, (170, 170, 170), 1)
        text(frame, "red = obstacle, yellow = drop", (20, 462), 0.45, (150, 150, 150), 1)
        loc = r["localised"] == "true"
        text(frame, "position: " + ("known" if loc else "looking for a marker"), (20, 500), 0.5, (90, 210, 90) if loc else (40, 170, 250), 1)
        text(frame, "%s   t = %.1f s" % (tid.split("_")[0], t), (20, 525), 0.5, (170, 170, 170), 1)
        # what the app said (last few lines)
        recent = [(ts, s) for ts, s in said if ts <= t][-6:]
        text(frame, "App said:", (935, 200), 0.55, (210, 210, 210), 1)
        y = 228
        for ts, s in recent:
            for j, ln in enumerate(wrap(s, 38)):
                text(frame, ("%5.1fs  " % ts if j == 0 else "        ") + ln, (935, y), 0.42, (230, 230, 230) if ts > t - 3 else (150, 150, 150), 1)
                y += 19
            y += 5
            if y > 560:
                break
        # caption bar: newest sentence (app) or obstacle warning
        if r["obstacle"]:
            obstacle = (r["obstacle"], t, r["action"])
        cap, capcol = "", (220, 220, 220)
        last_said = recent[-1] if recent else None
        if obstacle[1] >= 0 and t - obstacle[1] < 2.0 and (not last_said or obstacle[1] >= last_said[0]):
            cap, capcol = obstacle[0], COL.get(obstacle[2], (200, 200, 200))
        elif last_said and t - last_said[0] < 3.5:
            cap = last_said[1]
        cv2.rectangle(frame, (20, 600), (1260, 700), (45, 45, 45), -1)
        for j, ln in enumerate(wrap(cap, 70)[:2]):
            text(frame, ln, (40, 640 + j * 40), 0.95, capcol, 2)
        if t < nudge_until:
            text(frame, "belt: %s" % ("left" if nudge_dir < 0 else "right"), (1110, 690), 0.55, (200, 60, 200), 2)
        vw.write(frame)
    end = m.get("end", "")
    fin = frame.copy()
    cv2.rectangle(fin, (20, 600), (1260, 700), (45, 45, 45), -1)
    text(fin, ("Arrived at the right place" if good else "Result: " + verdict), (40, 660), 1.0, (90, 210, 90) if good else (60, 60, 235), 2)
    hold(fin, 18)

vw.release()
os.system("ffmpeg -y -loglevel error -i '%s' -c:v libx264 -preset veryfast -crf 23 -pix_fmt yuv420p '%s'" % (vw_path, out))
os.remove(vw_path)
print("wrote", out)
