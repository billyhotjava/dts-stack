import { useEffect, useState } from 'react';
import { Modal } from 'antd';
import type { SameSourceScreen } from '../importSameSource';
import type { ScreenConfig } from '../types';

type ImportAction = 'replace' | 'create-screen' | 'register-template';

export type ScreenImportClassification = 'PUBLIC' | 'INTERNAL' | 'SECRET' | 'CONFIDENTIAL';

const IMPORT_CLASSIFICATION_OPTIONS: Array<{ value: ScreenImportClassification; label: string }> = [
	{ value: 'PUBLIC', label: '公开 (PUBLIC)' },
	{ value: 'INTERNAL', label: '内部 (INTERNAL)' },
	{ value: 'SECRET', label: '秘密 (SECRET)' },
	{ value: 'CONFIDENTIAL', label: '机密 (CONFIDENTIAL)' },
];

const VALID_IMPORT_CLASSIFICATIONS = new Set<string>(['PUBLIC', 'INTERNAL', 'SECRET', 'CONFIDENTIAL']);

export function resolveImportClassification(...candidates: Array<unknown>): ScreenImportClassification {
	for (let i = 0; i < candidates.length; i += 1) {
		const raw = candidates[i];
		if (typeof raw === 'string') {
			const upper = raw.trim().toUpperCase();
			if (VALID_IMPORT_CLASSIFICATIONS.has(upper)) {
				return upper as ScreenImportClassification;
			}
		}
	}
	return 'INTERNAL';
}

type TemplateMeta = {
	name: string;
	description?: string;
	category?: string;
	tags?: string[];
};

export type ImportPreviewModalProps = {
	isOpen: boolean;
	onClose: () => void;
	fileName: string;
	parsedSpec: ScreenConfig;
	templateMeta?: TemplateMeta;
	validation: { errors: string[]; warnings: string[] };
	resourcesInlined: boolean;
	inlinedResourceCount: number;
	restoredResourceCount?: number;
	mode: 'editor' | 'marketplace' | 'list';
	showClassificationSelect?: boolean;
	defaultClassification?: ScreenImportClassification;
	onConfirm: (action: ImportAction, options?: { classification?: ScreenImportClassification }) => void;
	allowedActions?: ImportAction[];
	/** Sprint108 F1-T04: on-site screens whose last import came from the same file id. */
	sameSourceScreens?: SameSourceScreen[];
	sameSourceLoading?: boolean;
	onMergeInto?: (screenId: number) => void;
};

export function ImportPreviewModal({
	isOpen,
	onClose,
	fileName,
	parsedSpec,
	templateMeta,
	validation,
	resourcesInlined,
	inlinedResourceCount,
	restoredResourceCount = 0,
	mode,
	showClassificationSelect = false,
	defaultClassification,
	onConfirm,
	allowedActions,
	sameSourceScreens = [],
	sameSourceLoading = false,
	onMergeInto,
}: ImportPreviewModalProps) {
	const defaultActions: Array<{ value: ImportAction; label: string; description: string }> =
		mode === 'editor'
			? [
				{ value: 'replace', label: '替换当前大屏', description: '用导入内容替换当前编辑中的大屏配置' },
				{ value: 'create-screen', label: '创建为新大屏', description: '保留当前大屏，将导入内容创建为新大屏' },
			]
			: mode === 'list'
			? [
				{ value: 'create-screen', label: '创建为新大屏', description: '使用导入内容创建一个新的大屏草稿，导入后自动跳转编辑器' },
			]
			: [
				{ value: 'register-template', label: '注册为模板', description: '将导入内容添加到模板库中' },
				{ value: 'create-screen', label: '创建为大屏', description: '直接用导入内容创建一个新大屏' },
			];
	const actions = allowedActions && allowedActions.length > 0
		? defaultActions.filter((item) => allowedActions.includes(item.value))
		: defaultActions;
	const [selectedAction, setSelectedAction] = useState<ImportAction>(
		actions[0]?.value ?? (mode === 'editor' ? 'replace' : 'create-screen')
	);
	const [classification, setClassification] = useState<ScreenImportClassification>(
		resolveImportClassification(defaultClassification, parsedSpec.classification),
	);

	useEffect(() => {
		if (isOpen) {
			setClassification(resolveImportClassification(defaultClassification, parsedSpec.classification));
		}
	}, [isOpen, defaultClassification, parsedSpec.classification]);

	const hasErrors = validation.errors.length > 0;

	const componentCount = parsedSpec.components?.length ?? 0;
	const pageCount = parsedSpec.pages?.length ?? 0;

	return (
		<Modal
			open={isOpen}
			onCancel={onClose}
			onOk={() =>
				onConfirm(
					selectedAction,
					showClassificationSelect && selectedAction === 'create-screen'
						? { classification }
						: undefined,
				)
			}
			title="导入预览"
			width={520}
			okText="确认导入"
			cancelText="取消"
			okButtonProps={{ disabled: hasErrors }}
		>
			<div className="grid" style={{ gap: 16 }}>
				<div className="text-sm text-secondary">
					文件: {fileName}
				</div>

				<div className="rounded-md" style={{ padding: '12px 16px', background: 'var(--color-bg-secondary)' }}>
					<div className="font-semibold" style={{ marginBottom: 8 }}>基本信息</div>
					<div className="grid grid-cols-2 text-sm" style={{ gap: '6px 24px' }}>
						<div>名称: <strong>{templateMeta?.name || parsedSpec.name || '未命名'}</strong></div>
						<div>尺寸: <strong>{parsedSpec.width ?? '?'} × {parsedSpec.height ?? '?'}</strong></div>
						<div>组件数: <strong>{componentCount}</strong>{pageCount > 1 ? ` (${pageCount} 页)` : ''}</div>
						<div>主题: <strong>{parsedSpec.theme || '默认'}</strong></div>
						{resourcesInlined && (
							<div>资源内联: <strong>是 ({inlinedResourceCount} 张图片)</strong></div>
						)}
						{restoredResourceCount > 0 && (
							<div>资源恢复: <strong>是 ({restoredResourceCount} 个资源)</strong></div>
						)}
						{templateMeta?.category && (
							<div>分类: <strong>{templateMeta.category}</strong></div>
						)}
					</div>
					{templateMeta?.tags && templateMeta.tags.length > 0 && (
						<div className="text-xs" style={{ marginTop: 8 }}>
							标签: {templateMeta.tags.map((tag) => (
								<span
									key={tag}
									className="inline-block rounded-xs"
									style={{ padding: '1px 8px', marginRight: 4, background: 'var(--color-bg-tertiary)' }}
								>
									{tag}
								</span>
							))}
						</div>
					)}
				</div>

				<div
					className="rounded-md"
					style={{
						padding: '12px 16px',
						background: hasErrors ? 'rgba(239,68,68,0.06)' : 'rgba(16,185,129,0.06)',
						border: hasErrors ? '1px solid rgba(239,68,68,0.2)' : '1px solid rgba(16,185,129,0.2)',
					}}
				>
					<div className="font-semibold" style={{ marginBottom: 4 }}>校验结果</div>
					{hasErrors ? (
						<div className="text-sm" style={{ color: '#b91c1c' }}>
							{validation.errors.map((e, i) => <div key={i}>✗ {e}</div>)}
						</div>
					) : (
						<div className="text-sm" style={{ color: '#047857' }}>✓ 配置格式合法</div>
					)}
					{validation.warnings.length > 0 && (
						<div className="text-sm" style={{ color: '#92400e', marginTop: 4 }}>
							{validation.warnings.map((w, i) => <div key={i}>⚠ {w}</div>)}
						</div>
					)}
				</div>

				{!hasErrors && onMergeInto && (sameSourceLoading || sameSourceScreens.length > 0) && (
					<div
						className="rounded-md"
						style={{ padding: '12px 16px', border: '1px solid var(--color-brand)', background: 'rgba(59,130,246,0.04)' }}
						data-testid="same-source-screens"
					>
						<div className="font-semibold" style={{ marginBottom: 8 }}>现场已有同来源大屏</div>
						{sameSourceLoading ? (
							<div className="text-sm text-secondary">正在查找同来源大屏…</div>
						) : (
							sameSourceScreens.map((screen) => (
								<div key={screen.screenId} className="flex items-center justify-between text-sm" style={{ gap: 8, padding: '4px 0' }}>
									<span>
										{screen.screenName}（上次导入 {screen.revision || '-'}，{(screen.importedAt || '').slice(0, 10)}）
									</span>
									<button
										type="button"
										className="rounded-md"
										style={{ padding: '2px 10px', border: '1px solid var(--color-brand)', background: 'transparent', cursor: 'pointer' }}
										onClick={() => onMergeInto(screen.screenId)}
									>
										合并到该大屏
									</button>
								</div>
							))
						)}
						<div className="text-xs text-secondary" style={{ marginTop: 6 }}>
							合并会保留现场在编辑器里做过的调整；也可以继续选下面的“创建为新大屏”。
						</div>
					</div>
				)}

				{!hasErrors && (
					<div>
						<div className="font-semibold" style={{ marginBottom: 8 }}>导入方式</div>
						<div className="grid gap-sm">
							{actions.map((action) => (
								<label
									key={action.value}
									className="flex items-start cursor-pointer rounded-md"
									style={{
										gap: 8,
										padding: '10px 14px',
										border: selectedAction === action.value
											? '2px solid var(--color-brand)'
											: '1px solid var(--color-border)',
										background: selectedAction === action.value ? 'rgba(59,130,246,0.04)' : undefined,
									}}
								>
									<input
										type="radio"
										name="import-action"
										value={action.value}
										checked={selectedAction === action.value}
										onChange={() => setSelectedAction(action.value)}
										style={{ marginTop: 2 }}
									/>
									<div>
										<div className="font-medium">{action.label}</div>
										<div className="text-xs text-secondary">{action.description}</div>
									</div>
								</label>
							))}
						</div>
					</div>
				)}

				{!hasErrors && showClassificationSelect && selectedAction === 'create-screen' && (
					<div data-testid="import-preview-classification">
						<div className="font-semibold" style={{ marginBottom: 6 }}>
							大屏密级 <span style={{ color: '#ff4d4f' }}>*</span>
						</div>
						<select
							aria-label="大屏密级"
							value={classification}
							onChange={(e) => setClassification(resolveImportClassification(e.target.value))}
							className="w-full rounded-md text-sm"
							style={{
								padding: '8px 12px',
								border: '1px solid var(--color-border, #d9d9d9)',
								background: 'var(--color-bg-primary, #fff)',
							}}
						>
							{IMPORT_CLASSIFICATION_OPTIONS.map((opt) => (
								<option key={opt.value} value={opt.value}>
									{opt.label}
								</option>
							))}
						</select>
						<div className="text-xs text-secondary" style={{ marginTop: 4 }}>
							创建大屏时需指定密级（默认沿用模板合法密级或设为“内部”）。
						</div>
					</div>
				)}
			</div>
		</Modal>
	);
}
