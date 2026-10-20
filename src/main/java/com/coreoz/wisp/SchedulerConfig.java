package com.coreoz.wisp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.ThreadFactory;
import java.util.function.Supplier;

import com.coreoz.wisp.time.SystemTimeProvider;
import com.coreoz.wisp.time.TimeProvider;

import lombok.Builder;
import lombok.Getter;

/**
 * The configuration used by the scheduler
 */
@Getter
@Builder
public class SchedulerConfig {
	public static final Clock DEFAULT_CLOCK = Clock.systemDefaultZone();
	/**
	 * @deprecated Use {@link #DEFAULT_CLOCK} instead. It will be deleted in version 3.0.0.
	 */
	@Deprecated
	public static final TimeProvider DEFAULT_TIME_PROVIDER = new SystemTimeProvider(DEFAULT_CLOCK);
	private static final Duration NON_EXPIRABLE_THREADS = Duration.ofMillis(Long.MAX_VALUE);

	/**
	 * The minimum number of threads that will live in the jobs threads pool.
	 */
	@Builder.Default private final int minThreads = 0;
	/**
	 * The maximum number of threads that will live in the jobs threads pool.
	 */
	@Builder.Default private final int maxThreads = 10;
	/**
	 * The time after which idle threads will be removed from the threads pool.
	 * By default the thread pool does not scale down (duration = infinity ~ {@link Long#MAX_VALUE}ms)
	 */
	@Builder.Default private final Duration threadsKeepAliveTime = NON_EXPIRABLE_THREADS;
	/**
	 * The clock that will be used by the scheduler as its time source
	 */
	@Builder.Default private final Clock clock = DEFAULT_CLOCK;
	/**
	 * The thread factory used to create worker threads on which jobs will be executed
	 */
	@Builder.Default private final Supplier<ThreadFactory> threadFactory = WispThreadFactory::new;

	/**
	 * The time provider derived from the configured {@link #getClock()}.
	 * @deprecated Use {@link #getClock()} instead. It will be deleted in version 3.0.0.
	 */
	@Deprecated
	public TimeProvider getTimeProvider() {
		return timeProviderFromClock(clock);
	}

	/**
	 * Partial builder completed by Lombok: it keeps the deprecated {@link #timeProvider(TimeProvider)}
	 * entry point available while writing the single internal {@link #getClock()} field.
	 */
	public static class SchedulerConfigBuilder {
		/**
		 * Configure the time source using the deprecated {@link TimeProvider}.
		 * The provider is adapted to a {@link Clock} and written into the same {@code clock}
		 * field: if both {@code clock(...)} and {@code timeProvider(...)} are called, the last call wins.
		 * @deprecated Use {@code clock(Clock)} instead. It will be deleted in version 3.0.0.
		 */
		@Deprecated
		public SchedulerConfigBuilder timeProvider(TimeProvider timeProvider) {
			return clock(timeProvider == null ? null : clockFromTimeProvider(timeProvider));
		}
	}

	/**
	 * Adapt a deprecated {@link TimeProvider} to a {@link Clock}, so that the scheduler
	 * keeps a single internal time source.
	 */
	static Clock clockFromTimeProvider(TimeProvider timeProvider) {
		return new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneId.systemDefault();
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return Instant.ofEpochMilli(millis());
			}

			@Override
			public long millis() {
				return timeProvider.currentTime();
			}
		};
	}

	/**
	 * Adapt the configured {@link Clock} to the deprecated {@link TimeProvider}.
	 */
	private static TimeProvider timeProviderFromClock(Clock clock) {
		return new TimeProvider() {
			@Override
			public long currentTime() {
				return clock.millis();
			}
		};
	}
}
