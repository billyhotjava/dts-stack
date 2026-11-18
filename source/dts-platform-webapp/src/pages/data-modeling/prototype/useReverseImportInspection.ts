import { useEffect, useRef, useState } from "react";
import { useSearchParams } from "react-router";
import {
	cancelImportInspection,
	getImportInspectionJob,
	getImportInspectionResult,
	listImportInspections,
	submitImportInspection,
} from "@/api/modelImportInspectionJobsApi";
import type { DbtArchiveInspection, ModelSpecImportPreviewJob } from "@/api/modelSpecImportApi";

const active = (job: ModelSpecImportPreviewJob) => job.status === "QUEUED" || job.status === "RUNNING";
export function useReverseImportInspection(options: {
	departmentCode: string;
	preparePlan: () => Promise<string>;
	onBegin: (planId: string) => void;
	onComplete: (result: DbtArchiveInspection) => void;
	onBusy: (busy: boolean) => void;
	onError: (error: unknown) => void;
}) {
	const callbacks = useRef(options);
	callbacks.current = options;
	const [params, setParams] = useSearchParams();
	const jobId = params.get("importInspectionJobId") || "";
	const [job, setJob] = useState<ModelSpecImportPreviewJob | null>(null);
	const [available, setAvailable] = useState<ModelSpecImportPreviewJob[]>([]);
	const [submitting, setSubmitting] = useState(false);
	const mounted = useRef(true);
	useEffect(() => {
		mounted.current = true;
		return () => {
			mounted.current = false;
		};
	}, []);
	const resume = (id: string) => {
		setParams(
			(current) => {
				const next = new URLSearchParams(current);
				next.set("importInspectionJobId", id);
				next.delete("importRunId");
				next.delete("importPreviewJobId");
				return next;
			},
			{ replace: true },
		);
	};
	const clear = () =>
		setParams(
			(current) => {
				const next = new URLSearchParams(current);
				next.delete("importInspectionJobId");
				return next;
			},
			{ replace: true },
		);
	useEffect(() => {
		if (jobId) return;
		let current = true;
		listImportInspections()
			.then((rows) => {
				if (current) setAvailable(rows.filter(active));
			})
			.catch(() => undefined);
		return () => {
			current = false;
		};
	}, [jobId]);
	useEffect(() => {
		if (!jobId) return;
		let current = true;
		let timer: ReturnType<typeof setTimeout> | undefined;
		let began = false;
		callbacks.current.onBusy(true);
		const poll = async () => {
			try {
				const next = await getImportInspectionJob(jobId);
				if (!current) return;
				setJob(next);
				if (!began) {
					began = true;
					callbacks.current.onBegin(next.planId);
				}
				if (active(next)) {
					timer = setTimeout(() => void poll(), 1500);
					return;
				}
				if (next.status === "SUCCEEDED") {
					const result = await getImportInspectionResult(jobId);
					if (!current) return;
					callbacks.current.onComplete(result);
				} else if (next.status !== "CANCELLED") {
					callbacks.current.onError(new Error(next.errorMessage || "后台检查未完成，请重新上传检查。"));
				}
				if (current) {
					callbacks.current.onBusy(false);
					setParams(
						(previous) => {
							const nextParams = new URLSearchParams(previous);
							nextParams.delete("importInspectionJobId");
							return nextParams;
						},
						{ replace: true },
					);
				}
			} catch (error) {
				if (!current) return;
				callbacks.current.onError(error);
				callbacks.current.onBusy(false);
				const status = (error as { response?: { status?: number } } | null)?.response?.status;
				if (status === 403 || status === 404 || status === 410) {
					setJob(null);
					setParams(
						(previous) => {
							const nextParams = new URLSearchParams(previous);
							nextParams.delete("importInspectionJobId");
							return nextParams;
						},
						{ replace: true },
					);
					return;
				}
				timer = setTimeout(() => void poll(), 5000);
			}
		};
		void poll();
		return () => {
			current = false;
			if (timer) clearTimeout(timer);
		};
	}, [jobId, setParams]);
	const start = async (archive: File) => {
		if (submitting || jobId) return;
		const { departmentCode, preparePlan } = callbacks.current;
		setSubmitting(true);
		callbacks.current.onBusy(true);
		try {
			const planId = await preparePlan();
			if (!mounted.current) return;
			if (callbacks.current.departmentCode !== departmentCode) throw new Error("模型所属部门已变更，请重新开始识别。");
			const next = await submitImportInspection(planId, archive);
			if (mounted.current) {
				setJob(next);
				resume(next.jobId);
			}
		} catch (error) {
			if (mounted.current) {
				callbacks.current.onError(error);
				callbacks.current.onBusy(false);
			}
		} finally {
			if (mounted.current) setSubmitting(false);
		}
	};
	const cancel = async () => {
		if (!jobId) return;
		try {
			setJob(await cancelImportInspection(jobId));
		} catch (error) {
			callbacks.current.onError(error);
		}
	};
	return { job, jobId, available, start, resume, cancel, clear, submitting };
}
