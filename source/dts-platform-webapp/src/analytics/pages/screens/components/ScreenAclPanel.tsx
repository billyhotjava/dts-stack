import { Modal } from 'antd';
import { useEffect, useState } from 'react';
import { analyticsApi, type ScreenGrantCapabilities } from '../../../api/analyticsApi';
import { ClassificationSelect } from './ClassificationSelect';
import { ScreenGrantManager } from './ScreenGrantManager';

type Props = { open: boolean; screenName?: string; screenId?: string | number; onClose: () => void; isOwner?: boolean };

export function ScreenAclPanel({ open, screenId, screenName, onClose, isOwner }: Props) {
	const [capabilities, setCapabilities] = useState<ScreenGrantCapabilities | null>(null);

	useEffect(() => {
		if (!open || !screenId) {
			setCapabilities(null);
			return;
		}
		let cancelled = false;
		analyticsApi
			.getScreenGrantCapabilities(screenId)
			.then((caps) => {
				if (!cancelled) {
					setCapabilities(caps);
				}
			})
			.catch(() => {
				if (!cancelled) {
					setCapabilities(null);
				}
			});
		return () => {
			cancelled = true;
		};
	}, [open, screenId]);

	const canEditClassification = capabilities ? capabilities.canEditClassification : Boolean(isOwner);
	const isSelfDeptShareOnly =
		capabilities?.grantScopeMode === 'SELF_DEPT' && !capabilities?.canManageScreenAcl && !isOwner;

	return (
		<Modal
			open={open}
			onCancel={onClose}
			title={[isSelfDeptShareOnly ? '本部门数据共享' : '权限管理', screenName].filter(Boolean).join(' · ')}
			footer={null}
			width={880}
			styles={{ body: { maxHeight: '76vh', overflowY: 'auto' } }}
		>
			{/*
				Sprint-24 重构：「密级」是大屏元属性 + 权限维度，从编辑器画布设置面板
				迁移到这里。owner 在权限管理一处统一调整密级 + 共享名单 + 越级授权，
				避免视觉配置和访问控制混淆。
				Sprint-109 F5：密级作为可选参考标注，不作为跨部门行级数据筛选参数。
			*/}
			{screenId && !isSelfDeptShareOnly && (
				<div
					style={{
						marginBottom: 16,
						padding: '12px 14px',
						borderRadius: 8,
						border: '1px solid var(--color-border, rgba(0,0,0,0.08))',
						background: 'var(--color-surface-secondary, rgba(0,0,0,0.02))',
					}}
				>
					<div style={{ fontSize: 13, fontWeight: 600, marginBottom: 8 }}>大屏密级继承（可选标注）</div>
					<ClassificationSelect screenId={screenId} isOwner={canEditClassification} />
				</div>
			)}
			<ScreenGrantManager screenId={screenId} isOwner={isOwner} capabilities={capabilities} />
		</Modal>
	);
}
