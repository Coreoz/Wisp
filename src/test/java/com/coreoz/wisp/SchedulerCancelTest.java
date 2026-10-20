package com.coreoz.wisp;

import static com.coreoz.wisp.Utils.doNothing;
import static com.coreoz.wisp.Utils.waitOn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.fail;

import java.time.Duration;
import java.util.Queue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Test;

import com.coreoz.wisp.Utils.LatchJob;
import com.coreoz.wisp.Utils.SingleJob;
import com.coreoz.wisp.schedule.Schedules;

import lombok.Value;

/**
 * Tests about {@link Scheduler#cancel(String)} only
 */
public class SchedulerCancelTest {

	/**
	 * Safety net for synchronization-based waits: it is never the success criterion,
	 * only a generous guard so a broken scheduling cannot hang the suite.
	 */
	private static final long GUARD_TIMEOUT_IN_MILLIS = Duration.ofSeconds(10).toMillis();

	@Test
	public void cancel_should_throw_IllegalArgumentException_if_the_job_name_does_not_exist() {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());
		try {
			scheduler.cancel("job that does not exist");
			fail("Should not accept to cancel a job that does not exist");
		} catch (IllegalArgumentException e) {
			// as expected :)
		}
		scheduler.gracefullyShutdown();
	}

	@Test
	public void cancel_should_returned_a_job_with_the_done_status() throws Exception {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());
		scheduler.schedule("doNothing", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(100)));
		Job job = scheduler.cancel("doNothing").toCompletableFuture().get(1, TimeUnit.SECONDS);

		assertThat(job).isNotNull();
		assertThat(job.status()).isEqualTo(JobStatus.DONE);
		assertThat(scheduler.jobStatus().size()).isEqualTo(1);
		assertThat(job.name()).isEqualTo("doNothing");
		assertThat(job.runnable()).isSameAs(doNothing());

		scheduler.gracefullyShutdown();

		assertThat(job.executionsCount()).isEqualTo(0);
	}

	@Test
	public void second_cancel_should_return_either_the_first_promise_or_either_a_completed_future() throws Exception {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());
		LatchJob jobProcess = LatchJob.blocking();
		Job job = scheduler.schedule("job", jobProcess, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		try {
			// the job must be effectively running, otherwise the cancellation would complete
			// immediately and the second cancellation would not return the first promise
			assertThat(jobProcess.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the job to cancel should have started")
				.isTrue();
			assertThat(job.status()).isEqualTo(JobStatus.RUNNING);

			CompletionStage<Job> cancelFuture = scheduler.cancel("job");
			CompletionStage<Job> otherCancelFuture = scheduler.cancel("job");
			assertThat(cancelFuture).isSameAs(otherCancelFuture);
			assertThat(cancelFuture.toCompletableFuture().isDone())
				.as("the cancellation should not complete while the job is still running")
				.isFalse();

			jobProcess.release();
			cancelFuture.toCompletableFuture().get(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS);

			CompletionStage<Job> lastCancelFuture = scheduler.cancel("job");
			assertThat(lastCancelFuture.toCompletableFuture().isDone()).isTrue();
		} finally {
			jobProcess.release();
			scheduler.gracefullyShutdown();
		}
	}

	@Test
	public void cancelled_job_should_be_schedulable_again() throws Exception {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());
		scheduler.schedule("doNothing", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(100)));
		scheduler.cancel("doNothing").toCompletableFuture().get(1, TimeUnit.SECONDS);

		Job job = scheduler.schedule("doNothing", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(100)));

		assertThat(job).isNotNull();
		assertThat(job.status()).isEqualTo(JobStatus.SCHEDULED);
		assertThat(job.name()).isEqualTo("doNothing");
		assertThat(job.runnable()).isSameAs(doNothing());

		scheduler.gracefullyShutdown();
	}

	@Test
	public void cancelling_a_job_should_wait_until_it_is_terminated_and_other_jobs_should_continue_running()
			throws InterruptedException, ExecutionException, TimeoutException {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());

		SingleJob jobProcess1 = new SingleJob();
		LatchJob jobProcess2 = LatchJob.blocking();

		Job job1 = scheduler.schedule(jobProcess1, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
		Job job2 = scheduler.schedule(jobProcess2, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		try {
			// the job to cancel must be effectively running before it can be cancelled
			assertThat(jobProcess2.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the job to cancel should have started")
				.isTrue();
			assertThat(job2.status()).isEqualTo(JobStatus.RUNNING);

			// the only thread is busy with job2, so job1 cannot progress anymore
			int job1ExecutionsCount = job1.executionsCount();

			// the cancellation cannot complete while the job is still running
			CompletionStage<Job> cancelStage = scheduler.cancel(job2.name());
			assertThat(cancelStage.toCompletableFuture().isDone())
				.as("the cancellation should not complete while the job is still running")
				.isFalse();

			// let the running job finish: the cancellation can then complete
			jobProcess2.release();
			cancelStage.toCompletableFuture().get(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS);

			assertThat(job2.executionsCount()).isEqualTo(1);
			assertThat(jobProcess2.countExecuted.get()).isEqualTo(1);

			// once the cancelled job is done, the other job should run again
			// (at least 4 more executions, as in the original test)
			waitOn(jobProcess1, () -> job1.executionsCount() >= job1ExecutionsCount + 4, GUARD_TIMEOUT_IN_MILLIS);
			assertThat(job1.executionsCount()).isGreaterThanOrEqualTo(job1ExecutionsCount + 4);
		} finally {
			jobProcess2.release();
			scheduler.gracefullyShutdown();
		}
	}

	@Test
	public void a_job_should_be_cancelled_immediatly_if_it_has_the_status_ready() throws InterruptedException, ExecutionException, TimeoutException {
		Scheduler scheduler = new Scheduler(SchedulerConfig.builder().maxThreads(1).build());
		LatchJob longJobProcess = LatchJob.blocking();

		try {
			Job longJob = scheduler.schedule("Job 2", longJobProcess, Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

			// the long job occupies the only thread of the pool
			assertThat(longJobProcess.awaitExecutions(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS))
				.as("the long job should have started")
				.isTrue();
			assertThat(longJob.status()).isEqualTo(JobStatus.RUNNING);

			Job readyJob = scheduler.schedule("Job 1", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

			// no thread is available, so the second job can only be READY
			waitOn(scheduler, () -> readyJob.status() == JobStatus.READY, GUARD_TIMEOUT_IN_MILLIS);
			assertThat(readyJob.status()).isEqualTo(JobStatus.READY);

			// the cancellation completes while the long job is still running: this proves that
			// a READY job is cancelled immediately, without waiting for the pool thread
			scheduler.cancel(readyJob.name()).toCompletableFuture().get(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS);

			assertThat(longJobProcess.isRunning())
				.as("the long job should still be running when the cancellation completes")
				.isTrue();
			assertThat(readyJob.executionsCount()).isZero();
		} finally {
			longJobProcess.release();
			scheduler.gracefullyShutdown();
		}
	}

	@Test
	public void cancelling_a_job_should_wait_until_it_is_terminated_and_other_jobs_should_continue_running__races_test()
			throws Exception {
		for(int i=0; i<10; i++) {
			cancelling_a_job_should_wait_until_it_is_terminated_and_other_jobs_should_continue_running();
		}
	}


	@Test
	public void scheduling_a_done_job_should_keep_its_previous_stats() throws InterruptedException, ExecutionException, TimeoutException {
		Scheduler scheduler = new Scheduler();

		Job job = scheduler.schedule("job", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		// the stats are only meaningful once the job has been effectively executed
		waitOn(scheduler, () -> job.executionsCount() >= 1, GUARD_TIMEOUT_IN_MILLIS);
		assertThat(job.executionsCount())
			.as("the job must have been executed at least once before being cancelled")
			.isGreaterThanOrEqualTo(1);

		scheduler.cancel("job").toCompletableFuture().get(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS);
		Job newJob = scheduler.schedule("job", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1)));
		scheduler.gracefullyShutdown();

		assertThat(newJob.executionsCount()).isGreaterThanOrEqualTo(job.executionsCount());
		assertThat(newJob.lastExecutionEndedTimeInMillis()).isNotNull();
	}

	@Test
	public void check_that_a_done_job_scheduled_again_keeps_its_scheduler_stats() throws InterruptedException, ExecutionException, TimeoutException {
		Scheduler scheduler = new Scheduler();

		Job job = scheduler.schedule("job", doNothing(), Schedules.fixedDelaySchedule(Duration.ofMillis(1)));

		// the stats are only meaningful once the job has been effectively executed
		waitOn(scheduler, () -> job.executionsCount() >= 1, GUARD_TIMEOUT_IN_MILLIS);
		assertThat(job.executionsCount())
			.as("the first job must have been executed at least once before being cancelled")
			.isGreaterThanOrEqualTo(1);

		scheduler.cancel("job").toCompletableFuture().get(GUARD_TIMEOUT_IN_MILLIS, TimeUnit.MILLISECONDS);
		int beforeScheduledAgainCount = job.executionsCount();
		assertThat(beforeScheduledAgainCount).as("First job must have enough time to execute").isGreaterThan(0);

		Queue<ScheduledExecution> scheduledExecutions = new ConcurrentLinkedQueue<>();
		scheduler.schedule("job", doNothing(), (long currentTimeInMillis, int executionsCount, Long lastExecutionEndedTimeInMillis) -> {
			scheduledExecutions.add(ScheduledExecution.of(currentTimeInMillis, executionsCount, lastExecutionEndedTimeInMillis));
			return currentTimeInMillis;
		});
		// the schedule is evaluated once when the job is scheduled, so an additional entry
		// proves that the job has been executed and re-planned
		int entriesBeforeFirstExecution = scheduledExecutions.size();
		waitOn(
			scheduler,
			() -> scheduledExecutions.size() > entriesBeforeFirstExecution,
			GUARD_TIMEOUT_IN_MILLIS
		);
		scheduler.gracefullyShutdown();

		assertThat(scheduledExecutions)
			.as("the re-scheduled job must have been executed and re-planned at least once")
			.isNotEmpty();
		for(ScheduledExecution scheduledExecution : scheduledExecutions) {
			assertThat(scheduledExecution.executionsCount).isGreaterThanOrEqualTo(beforeScheduledAgainCount);
			assertThat(scheduledExecution.lastExecutionEndedTimeInMillis).isNotNull();
			assertThat(scheduledExecution.lastExecutionEndedTimeInMillis).isLessThanOrEqualTo(scheduledExecution.currentTimeInMillis);
		}
	}

	@Value(staticConstructor = "of")
	private static final class ScheduledExecution {
		private long currentTimeInMillis;
		private int executionsCount;
		private Long lastExecutionEndedTimeInMillis;
	}

}
