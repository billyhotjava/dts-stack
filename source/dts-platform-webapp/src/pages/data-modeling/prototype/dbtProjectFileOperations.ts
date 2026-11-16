import type { DbtDraftFile, DbtFileEditingPolicy } from "@/api/dbtImplementationDraftApi";

export type ProjectFileResult =
	| { ok: true; files: DbtDraftFile[]; activePath: string; targetPath: string }
	| { ok: false; error: string };

export const isReadOnlyProjectPath = (path: string, prefixes: readonly string[] = ["models/.dts_dependencies/"]) =>
	prefixes.some((item) => {
		const reserved = item.replace(/\\/g, "/").replace(/\/$/, "");
		return path === reserved || path.startsWith(`${reserved}/`);
	});

const normalize = (path: string) =>
	path
		.trim()
		.replace(/\\/g, "/")
		.split("/")
		.filter((part) => part && part !== ".")
		.join("/");
const contains = (parent: string, path: string) => parent === path || path.startsWith(`${parent}/`);
const failure = (error: string): ProjectFileResult => ({ ok: false, error });
const collides = (path: string, files: readonly DbtDraftFile[]) =>
	files.some((file) => contains(file.path, path) || contains(path, file.path));

export function projectPathIssue(raw: string, maxLength: number): string | null {
	const path = raw.trim().replace(/\\/g, "/");
	if (!path) return "请输入工程内的文件路径";
	if (path.length > maxLength) return "路径超过服务端允许的长度";
	if (path.startsWith("/") || /^[A-Za-z]:/.test(path)) return "请使用工程内的相对路径";
	if (
		path.split("/").includes("..") ||
		path.split("").some((character) => {
			const code = character.charCodeAt(0);
			return code < 32 || (code >= 127 && code <= 159);
		})
	) {
		return "路径不能包含上级目录或控制字符";
	}
	if (!normalize(path)) return "请输入完整的文件路径";
	return null;
}

/** Edits the current draft only; authorization and canonical validation remain on the server. */
export function addProjectFile(
	files: DbtDraftFile[],
	rawPath: string,
	policy: DbtFileEditingPolicy,
): ProjectFileResult {
	const issue = projectPathIssue(rawPath, policy.maxPathLength);
	if (issue) return failure(issue);
	if (rawPath.trim().replace(/\\/g, "/").endsWith("/")) return failure("新建文件需要填写文件名");
	const path = normalize(rawPath);
	if (files.length >= policy.maxFiles) return failure("草稿文件数量已达到服务端上限");
	if (isReadOnlyProjectPath(path, policy.immutablePathPrefixes)) return failure("此路径由平台管理，不能新增文件");
	if (collides(path, files)) return failure("新路径与已有文件或目录冲突");
	return { ok: true, files: [...files, { path, content: "" }], activePath: path, targetPath: path };
}

export function moveProjectPath(
	files: DbtDraftFile[],
	from: string,
	rawDestination: string,
	policy: DbtFileEditingPolicy,
	directory: boolean,
	preferredActivePath?: string,
): ProjectFileResult {
	const issue = projectPathIssue(rawDestination, policy.maxPathLength);
	if (issue) return failure(issue);
	const destination = normalize(rawDestination);
	const affected = files.filter((file) => (directory ? file.path.startsWith(`${from}/`) : file.path === from));
	if (!affected.length) return failure("文件或目录已变化，请重新选择");
	if (destination === from) return { ok: true, files, activePath: from, targetPath: from };
	if (directory && destination.startsWith(`${from}/`)) {
		return failure("不能将目录移动到自身内部");
	}
	if (affected.some((file) => isReadOnlyProjectPath(file.path, policy.immutablePathPrefixes))) {
		return failure("系统依赖文件不能重命名或移动");
	}
	const affectedPaths = new Set(affected.map((file) => file.path));
	const unaffected = files.filter((file) => !affectedPaths.has(file.path));
	const moved = affected.map((file) => ({ ...file, path: destination + file.path.slice(from.length) }));
	if (moved.some((file) => file.path.length > policy.maxPathLength)) return failure("移动后存在超过长度上限的文件路径");
	if (moved.some((file) => isReadOnlyProjectPath(file.path, policy.immutablePathPrefixes)))
		return failure("目标路径由平台管理");
	if (moved.some((file) => collides(file.path, unaffected))) return failure("目标路径与已有文件或目录冲突");
	const mapping = new Map(affected.map((file, index) => [file.path, moved[index]]));
	return {
		ok: true,
		files: files.map((file) => mapping.get(file.path) || file),
		activePath: preferredActivePath
			? mapping.get(preferredActivePath)?.path ||
				unaffected.find((file) => file.path === preferredActivePath)?.path ||
				moved[0].path
			: moved[0].path,
		targetPath: destination,
	};
}

export function removeProjectPath(
	files: DbtDraftFile[],
	path: string,
	policy: DbtFileEditingPolicy,
	directory: boolean,
	preferredActivePath?: string,
): ProjectFileResult {
	const affected = files.filter((file) => (directory ? file.path.startsWith(`${path}/`) : file.path === path));
	if (!affected.length) return failure("文件或目录已变化，请重新选择");
	if (affected.some((file) => isReadOnlyProjectPath(file.path, policy.immutablePathPrefixes))) {
		return failure("系统依赖文件不能删除");
	}
	const affectedPaths = new Set(affected.map((file) => file.path));
	const remaining = files.filter((file) => !affectedPaths.has(file.path));
	return {
		ok: true,
		files: remaining,
		activePath: remaining.find((file) => file.path === preferredActivePath)?.path || remaining[0]?.path || "",
		targetPath: path,
	};
}
