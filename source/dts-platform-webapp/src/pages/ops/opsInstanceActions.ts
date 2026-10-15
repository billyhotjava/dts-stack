/**
 * Lifecycle helpers for 任务实例监控 actions (S10DC-175).
 * Finished instances must not offer actions that only make sense while a run is in flight.
 */
const SUCCESS_STATUSES = new Set(["SUCCESS", "SUCCEEDED", "FINISHED", "SKIPPED"]);
const FAILED_STATUSES = new Set(["FAILED", "FAIL", "ERROR", "TIMED_OUT", "TIMEOUT", "UPSTREAM_FAILED"]);
const STOPPED_STATUSES = new Set(["CANCELLED", "CANCELED", "KILLED", "REMOVED"]);

const normalize = (status?: string | null) =>
	String(status ?? "")
		.trim()
		.toUpperCase();

export const isFailedInstanceStatus = (status?: string | null) => FAILED_STATUSES.has(normalize(status));

export const isTerminalInstanceStatus = (status?: string | null) => {
	const value = normalize(status);
	return SUCCESS_STATUSES.has(value) || FAILED_STATUSES.has(value) || STOPPED_STATUSES.has(value);
};

export interface InstanceActionAvailability {
	/** 终止实例 only applies to instances that are still preparing/queued/running. */
	showAbort: boolean;
	/** 重试 only applies to failed instances. */
	showRetry: boolean;
}

export const resolveInstanceActionAvailability = (status?: string | null): InstanceActionAvailability => ({
	showAbort: !isTerminalInstanceStatus(status),
	showRetry: isFailedInstanceStatus(status),
});
