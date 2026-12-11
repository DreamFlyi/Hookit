package com.dreamfly.hookit.demo;

import java.util.concurrent.atomic.AtomicInteger;

public final class DemoLogic {
    public static final AtomicInteger originalCalls = new AtomicInteger();
    public static String greeting(String input) {
        originalCalls.incrementAndGet();
        String marker = "hookit-demo-m0:";
        if ("throw".equals(input)) throw new IllegalArgumentException("Demo original exception");
        return marker + " v" + BuildConfig.REVISION + " / " + input;
    }
}
