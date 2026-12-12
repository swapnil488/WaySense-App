package com.waysense.app;

/** Wall clock for the guidance code. The virtual-room simulator (sim/) swaps it for a fake one. */
final class Clock {
    interface Source { long now(); }
    static volatile Source source = System::currentTimeMillis;
    static long now() { return source.now(); }
    private Clock() {}
}
