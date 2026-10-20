package com.coreoz.wisp.time;

import java.time.Clock;

/**
 * @deprecated Use {@link Clock} instead.
 * It will be deleted in version 3.0.0.
 */
@Deprecated
public class SystemTimeProvider implements TimeProvider {

    private final Clock defaultClock;

    public SystemTimeProvider(Clock defaultClock) {
        this.defaultClock = defaultClock;
    }

	public SystemTimeProvider() {
		this(Clock.systemDefaultZone());
	}

	@Override
	public long currentTime() {
		return defaultClock.millis();
	}

}
