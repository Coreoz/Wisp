package com.coreoz.wisp;

import static com.coreoz.wisp.Utils.waitOn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.fail;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.coreoz.wisp.schedule.Schedule;
import org.assertj.core.data.Offset;
import org.junit.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.coreoz.wisp.Utils.LatchJob;
import com.coreoz.wisp.Utils.SingleJob;
import com.coreoz.wisp.schedule.Schedules;
import com.coreoz.wisp.stats.SchedulerStats;
import com.coreoz.wisp.time.TimeProvider;

public class SchedulerTest {

	private static final Logger logger = LoggerFactory.getLogger(SchedulerTest.class);

	/**
	 * Safety net for synchronization-based waits: it is never the success criterion,
	 * only a generous guard so a broken scheduling cannot hang the suite.
	 */
	private static final long GUARD_TIMEOUT_IN_MILLIS = Duration.ofSeconds(10).toMillis();

	@Test
	public void check_that_two_job_cannot_be_scheduled_with_the_same_name() {
		Scheduler scheduler = new Scheduler();

		scheduler.schedule("job", Utils.doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
		try {
			scheduler.schedule("job", Utils.doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
			fail();
		} catch (IllegalArgumentException e) {
			// as expected
		}

		scheduler.gracefullyShutdown();
	}

	@Test
	public void should_run_a_single_job() throws InterruptedException {
		Scheduler scheduler = new Scheduler();
		SingleJob singleJob = new SingleJob();
		scheduler.schedule(
			"test",
			singleJob,
			Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ofMillis(1)))
		);

		waitOn(singleJob, () -> singleJob.countExecuted.get() > 0, 10000);

		scheduler.gracefullyShutdown();

		assertThat(singleJob.countExecuted.get()).isEqualTo(1);
	}

	@Test
	public void check_racing_conditions() throws InterruptedException {
		for(int i = 1; i <= 10000; i++) {
			should_run_each_job_once();
			logger.info("iteration {} done", i);
		}
		for(int i = 1; i <= 100; i++) {
			should_not_launch_job_early();
			logger.info("iteration {} done", i);
		}
	}

	@Test
	public void should_run_each_job_once() throws InterruptedException {
		Scheduler scheduler = new Scheduler(1);
		SingleJob job1 = new SingleJob();
		SingleJob job2 = new SingleJob();
		SingleJob job3 = new SingleJob();
		scheduler.schedule(
			"job1",
			job1,
			Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ofMillis(1)))
		);
		scheduler.schedule(
			"job2",
			job2,
			Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ofMillis(1)))
		);
		scheduler.schedule(
			"job3",
			job3,
			Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ofMillis(1)))
		);
		Thread thread1 = new Thread(() -> {
			waitOn(job1, () -> job1.countExecuted.get() > 0, 10000);
		});
		thread1.start();
		Thread thread2 = new Thread(() -> {
			waitOn(job2, () -> job2.countExecuted.get() > 0, 10000);
		});
		thread2.start();
		Thread thread3 = new Thread(() -> {
			waitOn(job3, () -> job3.countExecuted.get() > 0, 10000);
		});
		thread3.start();

		thread1.join();
		thread2.join();
		thread3.join();

		SchedulerStats stats = scheduler.stats();
		scheduler.gracefullyShutdown();

		assertThat(job1.countExecuted.get()).isEqualTo(1);
		assertThat(job2.countExecuted.get()).isEqualTo(1);
		assertThat(job3.countExecuted.get()).isEqualTo(1);

		// ensure that the initial thread limit is not exceeded
		assertThat(
			stats.getThreadPoolStats().getActiveThreads()
			+ stats.getThreadPoolStats().getIdleThreads()
		)
		.isLessThanOrEqualTo(1);
	}

	@Test
	public void should_not_launch_job_early() throws InterruptedException {
		// An offset clock proves that the job timestamps come from the configured clock:
		// a scheduler using the system clock would report timestamps about one hour in the past.
		Clock clock = Clock.offset(Clock.systemDefaultZone(), Duration.ofHours(1));
		Scheduler scheduler = new Scheduler(SchedulerConfig
			.builder()
			.maxThreads(1)
			.clock(clock)
			.build()
		);
		SingleJob job1 = new SingleJob();
		long beforeExecutionTime = clock.millis();
		Duration jobIntervalTime = Duration.ofMillis(40);

		Job job = scheduler.schedule(
			"job1",
			job1,
			Schedules.executeOnce(Schedules.fixedDelaySchedule(jobIntervalTime))
		);
		Thread thread1 = new Thread(() -> {
			waitOn(job1, () -> job1.countExecuted.get() > 0, 10000);
		});
		thread1.start();
		thread1.join();
		scheduler.gracefullyShutdown();

		assertThat(job.lastExecutionEndedTimeInMillis() - beforeExecutionTime)
			.isGreaterThanOrEqualTo(jobIntervalTime.toMillis());
	}

	@Test
	public void should_not_execute_past_job() throws InterruptedException {
		Scheduler scheduler = new Scheduler();
		SingleJob job1 = new SingleJob();

		scheduler.schedule(
			"job1",
			job1,
			Schedules.fixedDelaySchedule(Duration.ofMillis(-1000))
		);
		Thread thread1 = new Thread(() -> {
			waitOn(job1, () -> job1.countExecuted.get() > 0, 500);
		});
		thread1.start();
		thread1.join();
		scheduler.gracefullyShutdown();

		assertThat(job1.countExecuted.get()).isEqualTo(0);
	}

	@Test
	public void should_shutdown_instantly_if_no_job_is_running__races_test() {
		for(int i=0; i<10000; i++) {
			should_shutdown_instantly_if_no_job_is_running();
		}
	}

	@Test
	public void should_shutdown_instantly_if_no_job_is_running() {
		Scheduler scheduler = new Scheduler();

		scheduler.schedule("job1", () -> {}, Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ofSeconds(60))));
		scheduler.schedule("job2", () -> {}, Schedules.executeOnce(Schedules.fixedDelaySchedule(Duration.ofSeconds(20))));

		long beforeShutdownTime = System.currentTimeMillis();
		scheduler.gracefullyShutdown();

		assertThat(System.currentTimeMillis() - beforeShutdownTime).isLessThan(Duration.ofSeconds(5).toMillis());
	}

	@Test
	public void exception_in_schedule_should_not_alter_scheduler__races_test()
			throws InterruptedException {
		for(int i=0; i<1000; i++) {
			exception_in_schedule_should_not_alter_scheduler();
		}
	}

	@Test
	public void exception_in_schedule_should_not_alter_scheduler() throws InterruptedException {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());

		AtomicBoolean isJob1ExecutedAfterJob2 = new AtomicBoolean(false);
		SingleJob job2 = new SingleJob();
		SingleJob job1 = new SingleJob() {
			@Override
			public void run() {
				super.run();
				if(job2.countExecuted.get() > 0) {
					isJob1ExecutedAfterJob2.set(true);
				}
			}
		};

		scheduler.schedule("job1", job1, Schedules.fixedDelaySchedule(Duration.ofMillis(3)));
		scheduler.schedule("job2", job2, (currentTimeInMillis, executionsCount, lastExecutionTimeInMillis) -> {
			if(executionsCount == 0) {
				return currentTimeInMillis;
			}
			throw new RuntimeException("Expected exception");
		});

		Thread thread1 = new Thread(() -> {
			waitOn(job1, () -> isJob1ExecutedAfterJob2.get(), 10000);
		});
		thread1.start();
		thread1.join();
		Thread thread2 = new Thread(() -> {
			waitOn(job2, () -> job2.countExecuted.get() > 0, 10000);
		});
		thread2.start();
		thread2.join();

		scheduler.gracefullyShutdown();

		assertThat(isJob1ExecutedAfterJob2.get()).isTrue();
	}

	@Test
	public void exception_in_job_should_not_prevent_the_job_from_being_executed_again() throws InterruptedException {
		Scheduler scheduler = new Scheduler();
		LatchJob failingJob = LatchJob.counting(2, () -> { throw new RuntimeException("Excepted exception"); });

		Job job = scheduler.schedule(
			failingJob,
			Schedules.afterInitialDelay(
				Schedules.fixedDelaySchedule(Duration.ofMillis(5)),
				Duration.ZERO
			)
		);

		try {
			assertThat(failingJob.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the failing job should have been executed at least twice")
				.isTrue();
		} finally {
			scheduler.gracefullyShutdown();
		}

		assertThat(job.executionsCount()).isGreaterThan(1);
	}

	@Test
	public void check_that_a_scheduled_job_has_the_right_status() {
		Scheduler scheduler = new Scheduler();

		Job job = scheduler.schedule(Utils.doNothing(), Schedules.fixedDelaySchedule(Duration.ofSeconds(1)));

		assertThat(job.status()).isEqualTo(JobStatus.SCHEDULED);

		scheduler.gracefullyShutdown();
		assertThat(job.status()).isEqualTo(JobStatus.DONE);
	}

	@Test
	public void check_that_a_running_job_has_the_right_status() throws InterruptedException {
		Scheduler scheduler = new Scheduler();

		Job job = scheduler.schedule(Utils.TASK_THAT_SLEEPS_FOR_200MS, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
		Thread.sleep(40L);
		assertThat(job.status()).isEqualTo(JobStatus.RUNNING);
		scheduler.gracefullyShutdown();
		assertThat(job.status()).isEqualTo(JobStatus.DONE);
	}

	@Test
	public void check_that_a_long_running_job_does_not_prevent_other_jobs_to_run() throws InterruptedException {
		Scheduler scheduler = new Scheduler();
		LatchJob longRunningJob = LatchJob.blocking();

		Job job = scheduler.schedule(Utils.doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(10)));
		scheduler.schedule(longRunningJob, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		try {
			assertThat(longRunningJob.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the long running job should have started")
				.isTrue();

			int countBefore = job.executionsCount();
			waitOn(
				job,
				() -> job.executionsCount() >= countBefore + 4 || !longRunningJob.isRunning(),
				GUARD_TIMEOUT_IN_MILLIS
			);

			assertThat(job.executionsCount())
				.as("other jobs should be executed while the long running job is still running")
				.isGreaterThanOrEqualTo(countBefore + 4);
			assertThat(longRunningJob.isRunning())
				.as("the long running job should still be running")
				.isTrue();
		} finally {
			longRunningJob.release();
			scheduler.gracefullyShutdown();
		}
	}

	@Test
	public void check_that_metrics_are_correctly_updated_during_and_after_a_job_execution() throws InterruptedException {
		Scheduler scheduler = new Scheduler();

		Job job = scheduler.schedule(Utils.TASK_THAT_SLEEPS_FOR_200MS, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		Thread.sleep(25L);
		assertThat(job.executionsCount()).isZero();
		assertThat(job.lastExecutionEndedTimeInMillis()).isNull();
		assertThat(job.lastExecutionStartedTimeInMillis()).isCloseTo(System.currentTimeMillis(), Offset.offset(200L));
		assertThat(job.threadRunningJob()).isNotNull();

		scheduler.gracefullyShutdown();

		assertThat(job.executionsCount()).isOne();
		assertThat(job.lastExecutionEndedTimeInMillis()).isNotNull();
		assertThat(job.lastExecutionStartedTimeInMillis()).isNotNull();
		assertThat(job.threadRunningJob()).isNull();
	}

	@Test
	public void remove__verify_that_a_done_job_is_correctly_removed() {
		Scheduler scheduler = new Scheduler();
		Job job = scheduler.schedule(Utils.doNothing(), Schedule.willNeverBeExecuted);
		assertThat(scheduler.jobStatus()).contains(job);
		scheduler.remove(job.name());
		assertThat(scheduler.jobStatus()).isEmpty();
	}

	@Test(expected = IllegalArgumentException.class)
	public void remove__verify_that_a_non_existent_job_name_raises_an_illegal_argument_exception() {
		Scheduler scheduler = new Scheduler();
		scheduler.remove("does not exist");
	}

	@Test(expected = IllegalArgumentException.class)
	public void remove__verify_that_a_non_done_job_name_raises_an_illegal_argument_exception() {
		Scheduler scheduler = new Scheduler();
		Job job = scheduler.schedule(Utils.doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1000)));
		scheduler.remove(job.name());
	}

	@Test(expected = NullPointerException.class)
	public void should_fail_if_clock_is_null() {
		new Scheduler(SchedulerConfig.builder().maxThreads(1).clock(null).build());
	}

	@Test
	public void time_provider_and_clock_configurations_should_expose_the_same_time_source() {
		TimeProvider timeProvider = () -> 1_234_567_890_000L;
		Clock clock = Clock.fixed(Instant.ofEpochMilli(1_234_567_890_000L), ZoneId.systemDefault());

		SchedulerConfig viaTimeProvider = SchedulerConfig.builder().timeProvider(timeProvider).build();
		SchedulerConfig viaClock = SchedulerConfig.builder().clock(clock).build();

		assertThat(viaTimeProvider.getClock().millis()).isEqualTo(viaClock.getClock().millis());
		assertThat(viaTimeProvider.getTimeProvider().currentTime()).isEqualTo(viaClock.getClock().millis());
	}

	@Test
	public void the_last_time_source_configured_should_win() {
		TimeProvider timeProvider = () -> 1_234_567_890_000L;
		Clock otherClock = Clock.fixed(Instant.ofEpochMilli(1_000_000_000_000L), ZoneId.systemDefault());

		SchedulerConfig config = SchedulerConfig.builder()
			.clock(otherClock)
			.timeProvider(timeProvider)
			.build();

		assertThat(config.getClock().millis()).isEqualTo(1_234_567_890_000L);
	}

	@Test
	public void the_deprecated_time_provider_should_configure_the_scheduler_time_source() throws InterruptedException {
		Clock clock = Clock.offset(Clock.systemDefaultZone(), Duration.ofHours(1));
		Scheduler scheduler = new Scheduler(SchedulerConfig
			.builder()
			.maxThreads(1)
			.timeProvider(clock::millis)
			.build()
		);
		SingleJob job1 = new SingleJob();
		long beforeExecutionTime = clock.millis();
		Duration jobIntervalTime = Duration.ofMillis(40);

		Job job = scheduler.schedule(
			"job1",
			job1,
			Schedules.executeOnce(Schedules.fixedDelaySchedule(jobIntervalTime))
		);
		Thread thread1 = new Thread(() -> {
			waitOn(job1, () -> job1.countExecuted.get() > 0, 10000);
		});
		thread1.start();
		thread1.join();
		scheduler.gracefullyShutdown();

		assertThat(job.lastExecutionEndedTimeInMillis() - beforeExecutionTime)
			.isGreaterThanOrEqualTo(jobIntervalTime.toMillis());
	}
}
