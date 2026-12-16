import type { Role } from "#/entity";

export const RES_SCREEN_PATH = "/bi/screens/wind-res";

// Matches INFRA_MAINTAINERS on the RES project and read endpoints.
const RES_SCREEN_ROLES = new Set([
	"ADMIN",
	"OP_ADMIN",
	"INST_DATA_OWNER",
	"DEPT_DATA_OWNER",
	"INST_LEADER",
	"DEPT_LEADER",
]);

export function canBrowseResScreen(roles: readonly (Role | string)[]) {
	return roles.some((role) => {
		const code = typeof role === "string" ? role : role.code;
		return RES_SCREEN_ROLES.has(
			code
				.trim()
				.toUpperCase()
				.replace(/^ROLE_/, ""),
		);
	});
}
