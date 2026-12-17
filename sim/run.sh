#!/bin/sh
# Builds and runs the WaySense virtual-room tests on a plain JVM.
#   sim/run.sh [outDir] [scenarioFilter] [frames]
set -e
cd "$(dirname "$0")/.."
A=app/src/main/java/com/waysense/app
rm -rf build/sim-classes && mkdir -p build/sim-classes
javac -nowarn -d build/sim-classes sim/src/android/graphics/RectF.java sim/src/com/waysense/app/*.java \
  $A/Clock.java $A/FrameData.java $A/Scene.java $A/DepthObstacleFinder.java $A/NavigationAdvisor.java \
  $A/OccupancyMap.java $A/PathPlanner.java $A/Detection.java $A/BeltFusion.java \
  $A/IndoorMap.java $A/IndoorRouter.java $A/IndoorGuide.java $A/IndoorNavigator.java
if [ "$1" = "indoor" ]; then java -cp build/sim-classes com.waysense.app.IndoorSim "${2:-6}" ${3:-}; exit; fi
java -cp build/sim-classes com.waysense.app.Sim "${1:-build/sim-out}" "${2:-}" "${3:-}"
