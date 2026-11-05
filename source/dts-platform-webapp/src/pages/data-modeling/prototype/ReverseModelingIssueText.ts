// 每条问题按“说明；处理建议：…（问题代码）”显示。代码放在最后的括号里，只供排查，
// 阶段与分类是内部字段，不再拼到文字前面（缺省时曾显示成 UNKNOWN/GENERAL）。
export const issueText = (
	issues: Array<{
		code: string;
		message: string;
		recoveryAction?: string | null;
		stage?: string | null;
		category?: string | null;
		retryable?: boolean;
		correlationId?: string | null;
	}>,
) =>
	issues.length
		? issues
				.map(
					(issue) =>
						`${issue.message}${issue.recoveryAction ? `；处理建议：${issue.recoveryAction}` : ""}${issue.retryable == null ? "" : `；可重试：${issue.retryable ? "是" : "否"}`}${issue.correlationId ? `；关联号：${issue.correlationId}` : ""}（${issue.code}）`,
				)
				.join("\n")
		: "—";
