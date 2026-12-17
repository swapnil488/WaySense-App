# WaySense virtual-world test report (app v2.8, 12 Dec 2026)

The app's own guidance code (DepthObstacleFinder, OccupancyMap, PathPlanner, BeltFusion, NavigationAdvisor) runs on simulated ARCore depth and belt-ultrasonic readings from 82 virtual places. A virtual user wears the phone on the chest (1.3 m, tilted 40°) and walks at 0.8 m/s with natural sway. In the "Follow the app" walks the user obeys every instruction and must reach the goal without touching anything or stepping off an edge.

**Default run: 76 of 76 tests pass.** Known limits are listed separately and not counted.

**Robustness sweep:** every test was repeated with body height 1.15 / 1.30 / 1.45 m, phone tilt 32 / 40 / 50°, depth noise ×1 / ×1.6 and 2 random seeds (36 variants each). **2683 of 2736 walks pass (98.1%).**

| Place | Test | What happens | Default | Sweep (36) | Notes |
|---|---|---|---|---|---|
| Home | H01_bed_ahead | Bed straight ahead, walk right up to it | PASS | 36/36 |  |
| Home | H02_bed_close_start | Guiding starts 0.9 m from the bed (bed fills the view) | PASS | 36/36 |  |
| Home | H03_chair_left | Office chair just left of the path | PASS | 36/36 |  |
| Home | H04_desk | Desk across the path (75 cm top, thin legs) | PASS | 34/36 |  |
| Home | H05_low_box | Low 25 cm box (shoe rack) in the path | PASS | 36/36 |  |
| Home | H06_bin_beside_path | Waste bin 60 cm to the right of the path (not in the way) | PASS | 36/36 |  |
| Home | H07_sofa | Sofa against the far wall, straight ahead | PASS | 36/36 |  |
| Home | H08_coffee_table | Coffee table (45 cm) mostly right of the path | PASS | 36/36 |  |
| Home | H09_half_open_door | Door swung half open into the path from the left | PASS | 36/36 |  |
| Home | H10_kitchen_counter | Kitchen counter with overhanging top | PASS | 36/36 |  |
| Home | H11_rug_cables_threshold | Rug edge, floor cable and door threshold (1-2 cm) | PASS | 36/36 |  |
| Home | H12_dining_table | Dining table with chairs tucked in | PASS | 36/36 |  |
| Home | H13_drying_rack | Clothes drying rack (thin bars) across the path | PASS | 32/36 |  |
| Home | H14_toy_on_floor | Small toy (8 cm) on the floor | LIMIT | — | warns by 0.50 m: never warned — things under ~12 cm are ignored on purpose (floor texture, rugs, cables would cause constant false alarms) |
| Corridor | C01_corridor_clear | Open corridor 1.6 m wide, nothing in the way | PASS | 36/36 |  |
| Corridor | C02_door_ahead | Corridor ending at a closed door | PASS | 36/36 |  |
| Corridor | C03_wall_alongside | Walking next to a wall on the right (45 cm away) | PASS | 36/36 |  |
| Corridor | C04_wall_angled | Wall on the right closing in at 15 degrees | PASS | 36/36 |  |
| Corridor | C05_doorway | Walking through a 90 cm doorway | PASS | 36/36 |  |
| Corridor | C06_blocked_corridor | Boxes blocking a 1.2 m corridor completely | PASS | 36/36 |  |
| Corridor | C07_L_turn_right | Corridor turns right at the end | PASS | 36/36 |  |
| Corridor | C08_T_junction | T-junction: wall ahead, open both sides | PASS | 36/36 |  |
| Corridor | C09_narrow_corridor | Narrow corridor 1.0 m wide | PASS | 36/36 |  |
| Corridor | C10_open_door_into_corridor | Door standing open across the left half of the corridor | PASS | 36/36 |  |
| Corridor | C11_fire_extinguisher | Fire extinguisher on the side wall | PASS | 36/36 |  |
| Corridor | C12_pillar | Pillar in the middle of a wide hall, a bit right of the path | PASS | 36/36 |  |
| Corridor | C13_shiny_corridor | Shiny polished corridor (reflections) | PASS | 36/36 |  |
| Corridor | C14_dim_corridor | Dim corridor (60% of depth lost) ending at a door | PASS | 36/36 |  |
| Corridor | C15_dark_corridor | Dark corridor (88% of depth lost) ending at a door | PASS | 36/36 |  |
| Corridor | C16_glass_door | Glass door across the corridor (camera sees through it) | PASS | 36/36 |  |
| Corridor | C17_people_at_side | People standing at both sides of a corridor | PASS | 36/36 |  |
| Classroom | K01_classroom_aisle | Walking down a 90 cm aisle between desks and benches | PASS | 36/36 |  |
| Classroom | K02_bag_in_aisle | School bag lying in the aisle | PASS | 36/36 |  |
| Classroom | K03_chair_in_aisle | Chair pushed out into the aisle | PASS | 36/36 |  |
| Classroom | K04_teacher_desk | Teacher's desk at the front, mostly right of the path | PASS | 36/36 |  |
| Classroom | K05_dais_step_up | 20 cm platform (dais) at the front of the room | PASS | 36/36 |  |
| Classroom | K06_row_across | Row of benches and desks right across the path | PASS | 36/36 |  |
| Office | K07_open_drawer | Desk drawer left open into a 1.2 m office aisle | PASS | 36/36 |  |
| Classroom | K08_lab_stool | Lab stool (round seat on one post) in the path | PASS | 36/36 |  |
| Road | R01_uneven_pavement | Pavement with uneven tiles (up to 2.5 cm) | PASS | 36/36 |  |
| Road | R02_kerb_down | Kerb: pavement ends, road 15 cm lower | PASS | 34/36 |  |
| Road | R03_kerb_up | Kerb: road onto a 15 cm higher pavement | PASS | 28/36 |  |
| Road | R04_along_kerb | Walking along the pavement with the kerb 60 cm to the right | PASS | 36/36 |  |
| Road | R05_lamp_post | Lamp post (14 cm) in the path | PASS | 36/36 |  |
| Road | R06_sign_pole | Thin sign pole (6 cm) in the path | PASS | 36/36 |  |
| Road | R07_tree | Tree trunk (40 cm) slightly left of the path | PASS | 36/36 |  |
| Road | R08_parked_car | Car parked on the pavement, mostly right of the path | PASS | 36/36 |  |
| Road | R09_motorbike | Parked motorbike in the path | PASS | 36/36 |  |
| Road | R10_bollards | Walking between two bollards 1.5 m apart | PASS | 36/36 |  |
| Road | R11_pothole | Pothole 50 cm wide, 15 cm deep | PASS | 20/36 |  |
| Road | R12_open_drain | Open drain / manhole 70 cm wide, 1 m deep | PASS | 35/36 |  |
| Road | R13_speed_breaker | Speed breaker hump (8 cm) across the path | PASS | 35/36 |  |
| Road | R14_ramp_up | Wheelchair ramp going up (1:12) | PASS | 36/36 |  |
| Road | R15_steep_ramp_up | Steep ramp going up (1:8) | PASS | 36/36 |  |
| Road | R16_ramp_down | Ramp going down (1:12) | PASS | 36/36 |  |
| Road | R17_A_frame_sign | A-frame shop sign on the pavement | PASS | 36/36 |  |
| Road | R18_hanging_board | Shop board hanging at 1.0-1.4 m over the pavement | PASS | 36/36 |  |
| Road | R19_barrier_bar | Construction barrier: bar at 0.9-1.0 m on thin legs | PASS | 36/36 |  |
| Road | R20_wet_pavement | Wet shiny pavement next to a shop front (reflections) | PASS | 36/36 |  |
| Stairs | S01_stairs_down | Stairs going down | PASS | 36/36 |  |
| Stairs | S02_stairs_up | Stairs going up | PASS | 36/36 |  |
| Stairs | S03_single_step_down | Single 17 cm step down | PASS | 36/36 |  |
| Stairs | S04_single_step_up | Single 17 cm step up | PASS | 36/36 |  |
| Stairs | S05_stairwell_beside | Open stairwell with a rail 70 cm to the right (not ahead) | PASS | 36/36 |  |
| Stairs | S06_stairs_down_at_angle | Stairs going down, approached at 25 degrees | PASS | 36/36 |  |
| People | P01_person_standing | Person standing in the path | PASS | 36/36 |  |
| People | P02_person_towards | Person walking towards you (closing at 1.6 m/s) | PASS | 36/36 |  |
| People | P03_person_crossing | Person crossing 3.5 m ahead, gone before you get there | PASS | 36/36 |  |
| People | P04_slower_person_ahead | Catching up with a slower person walking ahead | PASS | 36/36 |  |
| Follow the app | N01_corridor_slalom | Corridor with boxes on alternate sides | PASS | 31/36 |  |
| Follow the app | N02_classroom_to_front | Classroom: aisle to the front with a bag in it | PASS | 32/36 |  |
| Follow the app | N03_living_room | Cross the living room to the window past sofa and table | PASS | 33/36 |  |
| Follow the app | N04_L_corridor | Get round the corner into the side corridor | PASS | 31/36 |  |
| Follow the app | N05_pavement | Pavement with a lamp post and a car parked half on it | PASS | 35/36 |  |
| Follow the app | N06_off_centre_door | Go through a door that is off to the right | PASS | 35/36 |  |
| Follow the app | N07_person_in_corridor | Get past a person standing in a 2.4 m corridor | PASS | 36/36 |  |
| Follow the app | N08_stairs_beside_route | Stairs going down on the left; walkway continues on the right | PASS | 36/36 |  |
| Limit | X01_head_height_branch | Tree branch at head height (1.55-1.85 m) | LIMIT | — | warns by 0.60 m: never warned — the phone looks down at the floor and the belt sensor is at the waist: nothing looks at head height |
| Limit | X02_glass_no_belt | Glass door with the belt switched off | LIMIT | — | warns by 0.60 m: never warned — the depth camera sees through glass; only the belt's ultrasonic sensor can catch it |
| Limit | X03_pitch_dark | Almost no light (97% of depth lost), door ahead | LIMIT-OK | — | ARCore needs some light; in the dark only the belt sees (up to 1.5 m) |
| Limit | X04_fast_cyclist | Cyclist crossing fast (18 km/h) just ahead | LIMIT-OK | — | fast crossing traffic needs a much longer look-ahead than the 1.5 m floor scan; not for road crossings |
| Limit | X05_tight_squeeze | Person in the middle of a 2.0 m corridor (78 cm gaps) | LIMIT-OK | — | gaps under ~80 cm get "Stop": the app keeps a 13 cm margin each side of the body, so the user must be almost exactly centred to pass |

## Weak spots (from the sweep)
- **Pothole, 50 cm wide and 15 cm deep (20/36):** often missed with a tall user, a shallow phone tilt and noisy depth. A hole smaller than the walking lane and only just deeper than the 12 cm drop threshold is hard to see.
- **Kerb going up, 15 cm (28/36):** the kerb sits right at the 15 cm "too low to count as an obstacle" threshold. Lowering the threshold to 12 cm was tried: it caused false alarms on speed breakers and 1:8 ramps, so it was reverted.
- **Follow-the-app walks (86–97%):** occasional loops or a bump in tight spaces (classroom aisle, L-corridor, slalom) when the phone is tilted steeply (50°) or the user is short.
- **Desk and drying rack:** with a short user and a steep tilt, the warning sometimes comes at 0.5–0.8 m instead of 0.8–0.85 m.

## Known limits (documented, not counted)
- Head-height branches (1.55–1.85 m): nothing looks that high. The phone looks down and the belt sensor is at the waist.
- Glass without the belt: the depth camera sees through glass. With the belt connected, glass doors pass (test C16).
- Things under ~12 cm (a toy, a pet bowl): ignored on purpose, to avoid constant false alarms from rugs, cables and thresholds.
- Fast crossing traffic and cyclists: the 1.5 m floor scan is far too short. WaySense is not for crossing roads.
- Very tight squeezes (under ~80 cm): the app says "Stop" unless the user is almost exactly centred in the gap.

## Not simulated
- YOLO object names.
- ARCore's own depth smoothing artefacts.
- Lighting and texture effects beyond pixel loss.
- Crowds.
- The phone tilting while you breathe or turn your torso.

## Indoor mode (v3.1) — virtual flat

`sim/run.sh indoor 6`: 11 tests × 6 seeds. A helper records two routes (entrance → kitchen →
bathroom, entrance → bedroom) with ARCore-like drift; a blind user who only hears the app
(~0.9 s per sentence) and feels the belt is then guided. Strict: any body contact fails.

| Test | Result |
|---|---|
| I01 same session, entrance → kitchen (90 cm door) | 6/6 |
| I02 same session, entrance → bedroom past coffee table | 6/6 |
| I03 same session, kitchen → bedroom (joins two routes) | 6/6 |
| I04 new session, marker 1 → bathroom (12 m, 80 cm door) | 3/6 (2 ended 1.0–1.1 m short, 1 door-frame touch) |
| I05 new session, marker 2 → bedroom | 4/6 |
| I06 new session, "I am at the kitchen" (no marker) → bedroom | 2/6 (mostly arrived 1.2–1.3 m off) |
| I07 chair left in the route after recording | 6/6 |
| I08 starts facing the wrong way | 6/6 |
| I09 strong veer (3°/s) → bathroom | 4/6 |
| I10 bathroom → entrance (route walked in reverse) | 5/6 |
| I11 no belt, voice only | 6/6 |
| **Total** | **54/66 (82%)** |

What the indoor test found and fixed in the app:
- Re-planning joined a route on the other side of a wall (bedroom → bathroom path 2.7 m away).
  Now it goes back along the user's own trail and only hops 1.2 m to a route.
- "Turn right first" followed at once by "Turn right now" (double turn). Intro now covers it.
- Turn-now timing ignored speech time: now said at 0.5 m + walking speed × 1 s before the turn.
- Planner remembered the walking direction after the user turned round on the spot and steered
  back into the room (wrong-way "Go left" at the bathroom door). A turn of >100° resets it.
- At doorways the planner picked any clear way, so "Go right" took users past the door. In
  Indoor mode the planner now prefers the recorded route's direction.
- New: belt nudges (soft left/right pulse) keep the user on the route; speech only for turns and
  big errors. Doorway scenarios D01–D07 added to the main suite (no doorway test existed).

Limits: one marker sets heading to ~3°, so 12 m later the position can be ~1 m off; "I am at"
depends on facing the same way as when the place was saved. Narrow (80 cm) doors approached at
an angle still cause occasional frame touches — a cane would find them.

Robustness sweep after the v3.1 planner changes (83 scenarios × 36 variants): 2935/2988 walks
pass (98.2%; v3.0 was 98.1% on 76 scenarios). All seven doorway scenarios 36/36.
