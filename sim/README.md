# WaySense virtual-room tests

Runs the app's real guidance code (DepthObstacleFinder, OccupancyMap, PathPlanner,
NavigationAdvisor) on fake ARCore depth frames from virtual rooms, on a plain JVM (no phone).

    sim/run.sh                      # all scenarios, pass/fail + what the app would say
    sim/run.sh build/sim-out 05     # one scenario (id contains "05")
    sim/run.sh sweep                # each scenario over 36 body-height / phone-tilt / noise variants
    sim/run.sh build/sim-vid "" frames && python3 sim/make_video.py build/sim-vid tests.mp4
    sim/run.sh indoor 6             # Indoor mode in a virtual flat, 6 seeds per test
    sim/run.sh indoor 3 I04         # one Indoor test
    java -cp build/sim-classes com.waysense.app.FloorTest   # office: 2 floors, 40 rooms, lift hand-off
    java -cp build/sim-classes com.waysense.app.IndoorSim video build/indoor-vid 6 \
        && python3 sim/make_indoor_video.py build/indoor-vid indoor.mp4   # Indoor mode video
    sim/run.sh build/door-vid D0 frames && python3 sim/make_video.py build/door-vid doors.mp4

**Indoor mode test** (IndoorSim.java): a sighted helper records two routes through a virtual flat
(entrance, living room, kitchen, bathroom, bedroom; 90 cm and 80 cm doorways, sofa, coffee table,
dining table, bed), naming places, with ARCore-like drift (~0.4°/m, ~1 cm/m). Then a blind user who
only hears the app (each sentence takes ~0.9 s to say) and feels the belt is guided to a room. New
sessions start in a random world frame and must find a printed wall marker (seen only within
~1.5 m, in the camera's view, from the front) or use "I am at the kitchen". The obstacle pipeline
runs on rendered depth and the user reacts to it as well. Any body contact fails the run.

The virtual user wears the phone at chest height (1.3 m, tilted 40° down), walks at 0.8 m/s with
natural sway, and the depth has ARCore-like noise, holes, low-confidence pixels and (on shiny
floors) mirror reflections. Not simulated: the belt's ultrasonic sensors, YOLO labels, moving
people, and ARCore's own depth smoothing quirks — real walks are still the final check.
