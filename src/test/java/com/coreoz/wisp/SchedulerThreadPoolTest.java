package com.coreoz.wisp;

import static com.coreoz.wisp.Utils.waitOn;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.coreoz.wisp.Utils.LatchJob;
import com.coreoz.wisp.Utils.SingleJob;
import com.coreoz.wisp.schedule.Schedules;
import com.coreoz.wisp.stats.SchedulerStats;
import com.coreoz.wisp.stats.ThreadPoolStats;

public class SchedulerThreadPoolTest {

	/**
	 * Safety net for synchronization-based waits: it is never the success criterion,
	 * only a generous guard so a broken pool cannot hang the suite.
	 */
	private static final long GUARD_TIMEOUT_IN_MILLIS = Duration.ofSeconds(10).toMillis();

	@Test
	public void thread_pool_should_scale_down_when_no_more_tasks_need_executing() throws InterruptedException {
		Scheduler scheduler = new Scheduler(
			SchedulerConfig
				.builder()
				.threadsKeepAliveTime(Duration.ofMillis(50))
				.build()
		);

		SchedulerStats stats;
		try {
			runTwoConcurrentJobsForAtLeastFiftyIterations(scheduler);
			scheduler.cancel("job1");
			scheduler.cancel("job2");

			// the keep-alive is applied by the JDK thread pool itself: wait for the expected
			// state instead of calibrating a fixed wait on the keep-alive duration
			Object poolStateMonitor = new Object();
			waitOn(poolStateMonitor, () -> hasNoThreadInPool(scheduler), GUARD_TIMEOUT_IN_MILLIS);

			stats = scheduler.stats();
		} finally {
			scheduler.gracefullyShutdown();
		}

		assertThat(
			stats.getThreadPoolStats().getActiveThreads()
			+ stats.getThreadPoolStats().getIdleThreads()
		)
		.isEqualTo(0);
		assertThat(stats.getThreadPoolStats().getLargestPoolSize()).isGreaterThanOrEqualTo(1);
	}

	@Test
	public void should_not_create_more_threads_than_jobs_scheduled_over_time__races_test()
			throws InterruptedException {
		for(int i=0; i<100; i++) {
			should_not_create_more_threads_than_jobs_scheduled_over_time();
		}
	}

	@Test
	public void should_not_create_more_threads_than_jobs_scheduled_over_time() throws InterruptedException {
		Scheduler scheduler = new Scheduler();

		runTwoConcurrentJobsForAtLeastFiftyIterations(scheduler);

		SchedulerStats stats = scheduler.stats();
		scheduler.gracefullyShutdown();

		assertThat(
			stats.getThreadPoolStats().getActiveThreads()
			+ stats.getThreadPoolStats().getIdleThreads()
		)
		// 1 thread for each task => 2
		// but since most of the thread pool logic is delegated to ThreadPoolExecutor
		// we do not have precise control on how much threads will be created.
		// So we mostly want to check that not all threads of the pool are created.
		.isLessThanOrEqualTo(5);
	}

	@Test
	public void should_provide_accurate_pool_size_stats() throws InterruptedException {
		Scheduler scheduler = new Scheduler();
		LatchJob job = LatchJob.blocking();

		SchedulerStats stats;
		try {
			scheduler.schedule(job, Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ZERO)));

			// the measurement is only meaningful once the job is proven to be running
			assertThat(job.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the blocking job should have started")
				.isTrue();

			// the job is still blocked here, so the pool necessarily has one active thread
			stats = scheduler.stats();
		} finally {
			job.release();
			scheduler.gracefullyShutdown();
		}

		assertThat(stats.getThreadPoolStats().getActiveThreads()).isEqualTo(1);
		assertThat(stats.getThreadPoolStats().getIdleThreads()).isEqualTo(0);
		assertThat(stats.getThreadPoolStats().getMinThreads()).isEqualTo(0);
		assertThat(stats.getThreadPoolStats().getMaxThreads()).isEqualTo(10);
		assertThat(stats.getThreadPoolStats().getLargestPoolSize()).isEqualTo(1);
	}

	private static boolean hasNoThreadInPool(Scheduler scheduler) {
		ThreadPoolStats poolStats = scheduler.stats().getThreadPoolStats();
		return poolStats.getActiveThreads() + poolStats.getIdleThreads() == 0;
	}

	private void runTwoConcurrentJobsForAtLeastFiftyIterations(Scheduler scheduler)
			throws InterruptedException {
		SingleJob job1 = new SingleJob();
		SingleJob job2 = new SingleJob();

		scheduler.schedule("job1", job1, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
		scheduler.schedule("job2", job2, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		waitOn(job1, () -> job1.countExecuted.get() > 50, GUARD_TIMEOUT_IN_MILLIS);
		waitOn(job2, () -> job2.countExecuted.get() > 50, GUARD_TIMEOUT_IN_MILLIS);

		assertThat(job1.countExecuted.get())
			.as("job1 should have been executed more than fifty times")
			.isGreaterThan(50);
		assertThat(job2.countExecuted.get())
			.as("job2 should have been executed more than fifty times")
			.isGreaterThan(50);
	}

}
