package com.coreoz.wisp.time;

/**
 * The time provider that will be used by the scheduler to plan jobs
 * @deprecated Use {@link java.time.Clock} instead.
 * It will be deleted in version 3.0.0.
 */
@Deprecated
public interface TimeProvider {

	/**
	 * Returns the current time in milliseconds
	 */
	long currentTime();

}
