# WaySense virtual-room tests

Runs the app's real guidance code (DepthObstacleFinder, OccupancyMap, PathPlanner,
NavigationAdvisor) on fake ARCore depth frames from virtual rooms, on a plain JVM (no phone).

    sim/run.sh                      # all scenarios, pass/fail + what the app would say
    sim/run.sh build/sim-out 05     # one scenario (id contains "05")
    sim/run.sh sweep                # each scenario over 36 body-height / phone-tilt / noise variants
    sim/run.sh build/sim-vid "" frames && python3 sim/make_video.py build/sim-vid tests.mp4

The virtual user wears the phone at chest height (1.3 m, tilted 40° down), walks at 0.8 m/s with
natural sway, and the depth has ARCore-like noise, holes, low-confidence pixels and (on shiny
floors) mirror reflections. Not simulated: the belt's ultrasonic sensors, YOLO labels, moving
people, and ARCore's own depth smoothing quirks — real walks are still the final check.
