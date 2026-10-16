package com.coreoz.wisp;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class Utils {

	public static final Runnable TASK_THAT_SLEEPS_FOR_200MS = () -> {
		try {
			Thread.sleep(200);
		} catch (InterruptedException e) {
			throw new RuntimeException("Should not be interrupted", e);
		}
	};

	public static class SingleJob implements Runnable {
		AtomicInteger countExecuted = new AtomicInteger(0);

		@Override
		public void run() {
			countExecuted.incrementAndGet();
			synchronized (this) {
				notifyAll();
			}
		}
	}

	/**
	 * A test job that counts its executions and signals them through a {@link CountDownLatch}.<br/>
	 * <br/>
	 * It enables deterministic, synchronization-based assertions: a test can wait for a given
	 * number of executions (the {@code awaitExecutions} timeout being only a safety net) instead
	 * of relying on a wall-clock window. A blocking job (see {@link #blocking()}) additionally
	 * keeps running until {@link #release()} is called, so a test can prove that other jobs
	 * progressed while it was still running.
	 */
	public static class LatchJob implements Runnable {
		private final CountDownLatch executionsLatch;
		private final CountDownLatch releaseLatch;
		private final Runnable process;
		private final AtomicBoolean running = new AtomicBoolean(false);
		AtomicInteger countExecuted = new AtomicInteger(0);

		private LatchJob(int expectedExecutions, Runnable process, boolean blockUntilReleased) {
			this.executionsLatch = new CountDownLatch(expectedExecutions);
			this.process = process;
			this.releaseLatch = blockUntilReleased ? new CountDownLatch(1) : null;
		}

		/**
		 * A job that signals each of its executions and runs {@code process} on each one.
		 * @param expectedExecutions the number of executions to wait for using
		 * {@link #awaitExecutions(long, TimeUnit)}
		 */
		public static LatchJob counting(int expectedExecutions, Runnable process) {
			return new LatchJob(expectedExecutions, process, false);
		}

		/**
		 * A job that signals its start then blocks until {@link #release()} is called.
		 */
		public static LatchJob blocking() {
			return new LatchJob(1, null, true);
		}

		@Override
		public void run() {
			countExecuted.incrementAndGet();
			running.set(true);
			executionsLatch.countDown();
			synchronized (this) {
				notifyAll();
			}
			try {
				if (process != null) {
					process.run();
				}
				if (releaseLatch != null) {
					releaseLatch.await();
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new RuntimeException("Should not be interrupted", e);
			} finally {
				running.set(false);
			}
		}

		/**
		 * Waits (up to {@code maxWait}) for the job to have been executed {@code expectedExecutions} times.
		 * The returned value must always be asserted: the timeout is a safety net, not the success criterion.
		 */
		public boolean awaitExecutions(long maxWait, TimeUnit unit) throws InterruptedException {
			return executionsLatch.await(maxWait, unit);
		}

		/**
		 * Unblocks a blocking job. It must always be called, before the scheduler is shut down.
		 */
		public void release() {
			if (releaseLatch != null) {
				releaseLatch.countDown();
			}
		}

		public boolean isRunning() {
			return running.get();
		}
	}

	public static void waitOn(Object lockOn, Supplier<Boolean> condition, long maxWait) {
		long currentTime = System.currentTimeMillis();
		long waitUntil = currentTime + maxWait;
		while(!condition.get() && waitUntil > currentTime) {
			synchronized (lockOn) {
				try {
					lockOn.wait(5);
				} catch (InterruptedException e) {
				}
			}
			currentTime = System.currentTimeMillis();
		}
	}

	// a do nothing runnable
	private static Runnable doNothing = () -> {};
	public static Runnable doNothing() {
		return doNothing;
	}

}
