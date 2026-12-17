package com.waysense.app;

/**
 * What WaySense is doing. Volume up / down cycles through these; each switch is announced.
 * Obstacle and drop-off warnings (Walk mode) keep running underneath every other mode.
 */
enum Mode {
    WALK("Walk mode", "Obstacle and step warnings."),
    LOOK("Look mode", "Obstacle warnings are off. Hold volume up to hear what is in front of you. Hold volume down to ask a question."),
    OUTDOOR("Outdoor mode", "Hold volume down and say where you want to go. Hold volume up to repeat the next turn."),
    INDOOR("Indoor mode", "Hold volume down and say take me to, and a place. To record a new route, say start recording. Hold volume up for the next turn.");

    final String spoken;
    final String hint;

    Mode(String spoken, String hint) {
        this.spoken = spoken;
        this.hint = hint;
    }

    Mode next() { return values()[(ordinal() + 1) % values().length]; }

    Mode previous() { return values()[(ordinal() + values().length - 1) % values().length]; }
}
