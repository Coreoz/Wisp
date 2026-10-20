package com.coreoz.wisp;

import static com.coreoz.wisp.Utils.doNothing;
import static com.coreoz.wisp.Utils.waitOn;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.coreoz.wisp.Utils.LatchJob;
import com.coreoz.wisp.schedule.Schedules;

public class SchedulerShutdownTest {

	/**
	 * Safety net for synchronization-based waits: it is never the success criterion,
	 * only a generous guard so a broken shutdown cannot hang the suite.
	 */
	private static final long GUARD_TIMEOUT_IN_MILLIS = Duration.ofSeconds(10).toMillis();

	@Test
	public void shutdown_should_be_immediate_if_no_job_is_running() {
		Scheduler scheduler = new Scheduler();
		Duration shutdownTimeout = Duration.ofSeconds(10);

		long beforeShutdown = System.nanoTime();
		scheduler.gracefullyShutdown(shutdownTimeout);
		long shutdownDurationInMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beforeShutdown);

		// the shutdown must not consume its timeout when there is nothing to wait for:
		// the bound is relative to the configured timeout so that a real overrun fails the test
		assertThat(shutdownDurationInMillis)
			.as("the shutdown should not consume its timeout when no job is running")
			.isLessThan(shutdownTimeout.toMillis() / 4);
	}

	@Test
	public void second_shutdown_should_still_wait_for_its_timeout() throws InterruptedException {
		Scheduler scheduler = new Scheduler();
		LatchJob blockingJob = LatchJob.blocking();

		try {
			scheduler.schedule(blockingJob, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
			assertThat(blockingJob.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the blocking job should have started")
				.isTrue();

			// the first shutdown gives up after its short timeout: the job is still running
			scheduler.gracefullyShutdown(Duration.ofMillis(20));

			Thread secondShutdown = new Thread(scheduler::gracefullyShutdown, "second shutdown");
			secondShutdown.start();
			secondShutdown.join(200L);

			// the second shutdown can only return once the running job is finished
			assertThat(secondShutdown.isAlive())
				.as("the second shutdown should still wait for the running job")
				.isTrue();

			blockingJob.release();
			secondShutdown.join(GUARD_TIMEOUT_IN_MILLIS);

			assertThat(secondShutdown.isAlive())
				.as("the second shutdown should end once the running job is released")
				.isFalse();
		} finally {
			blockingJob.release();
			scheduler.gracefullyShutdown();
		}
	}

	@Test
	public void ready_job_should_finish_without_being_executed_during_shutdown() throws InterruptedException {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());
		LatchJob blockingJob = LatchJob.blocking();

		try {
			scheduler.schedule(blockingJob, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
			assertThat(blockingJob.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the blocking job should have started")
				.isTrue();

			Job jobThatWillNotBeExecuted = scheduler.schedule(
				doNothing(),
				Schedules.fixedDelaySchedule(Duration.ofMillis(1))
			);

			// the only thread of the pool is busy, so the job can only be READY
			waitOn(scheduler, () -> jobThatWillNotBeExecuted.status() == JobStatus.READY, GUARD_TIMEOUT_IN_MILLIS);
			assertThat(jobThatWillNotBeExecuted.status()).isEqualTo(JobStatus.READY);

			Thread shutdownThread = new Thread(scheduler::gracefullyShutdown, "shutdown");
			shutdownThread.start();

			// the pending job is discarded by the shutdown, without ever being executed
			waitOn(scheduler, () -> jobThatWillNotBeExecuted.status() == JobStatus.DONE, GUARD_TIMEOUT_IN_MILLIS);
			assertThat(jobThatWillNotBeExecuted.status()).isEqualTo(JobStatus.DONE);
			assertThat(jobThatWillNotBeExecuted.executionsCount()).isZero();

			// the shutdown only ends once the running job is released
			blockingJob.release();
			shutdownThread.join(GUARD_TIMEOUT_IN_MILLIS);
			assertThat(shutdownThread.isAlive())
				.as("the shutdown should end once the running job is released")
				.isFalse();
		} finally {
			blockingJob.release();
			scheduler.gracefullyShutdown();
		}
	}

}
