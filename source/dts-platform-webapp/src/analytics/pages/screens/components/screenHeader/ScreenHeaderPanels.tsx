import type { ReactNode } from 'react';
import type { ScreenVersion, ScreenVersionDiff } from '../../../../api/analyticsApi';
import type { ScreenHistoryView } from './ScreenHeaderMenus';
import { PublishResultModal } from '../PublishResultModal';
import { ScreenConflictPanel, type ScreenUpdateConflict } from '../ScreenConflictPanel';
import { ScreenVersionComparePanel } from '../ScreenVersionComparePanel';
import { VersionHistoryPanel } from '../VersionHistoryPanel';
import type { PublishInfo } from './helpers';

interface ScreenHeaderPanelsProps {
    publishModalOpen: boolean;
    onClosePublishModal: () => void;
    publishInfo: PublishInfo | null;
    isOwner: boolean;
    showConflictPanel: boolean;
    lastConflict: ScreenUpdateConflict | null;
    conflictLoading: boolean;
    onCloseConflictPanel: () => void;
    onReloadLatestDraft: () => void | Promise<void>;
    onSelectConflictComponents: (ids: string[]) => void;
    showVersionComparePanel: boolean;
    versionDiff: ScreenVersionDiff | null;
    onCloseVersionComparePanel: () => void;
    versionCandidates: ScreenVersion[];
    isLoadingVersions: boolean;
    onConfirmVersionCompare: (fromVersionId: string, toVersionId: string) => void | Promise<void>;
    onConfirmVersionRollback?: (versionId: string) => void | Promise<void>;
    historyView: ScreenHistoryView | null;
    onHistoryViewChange: (view: ScreenHistoryView) => void;
    onCloseVersionHistoryPanel: () => void;
    importRecords?: ReactNode;
}

export function ScreenHeaderPanels({
    publishModalOpen,
    onClosePublishModal,
    publishInfo,
    isOwner,
    showConflictPanel,
    lastConflict,
    conflictLoading,
    onCloseConflictPanel,
    onReloadLatestDraft,
    onSelectConflictComponents,
    showVersionComparePanel,
    versionDiff,
    onCloseVersionComparePanel,
    versionCandidates,
    isLoadingVersions,
    onConfirmVersionCompare,
    onConfirmVersionRollback,
    historyView,
    onHistoryViewChange,
    onCloseVersionHistoryPanel,
    importRecords,
}: ScreenHeaderPanelsProps) {
    return (
        <>
            <PublishResultModal
                open={publishModalOpen}
                onClose={onClosePublishModal}
                publishInfo={publishInfo}
                isOwner={isOwner}
            />

            <ScreenConflictPanel
                open={showConflictPanel}
                conflict={lastConflict}
                loading={conflictLoading}
                onClose={onCloseConflictPanel}
                onReloadLatest={onReloadLatestDraft}
                onSelectConflictComponents={onSelectConflictComponents}
            />

            <ScreenVersionComparePanel
                open={showVersionComparePanel}
                diff={versionDiff}
                onClose={onCloseVersionComparePanel}
            />

            {historyView && (
                <VersionHistoryPanel
                    open
                    view={historyView}
                    onViewChange={onHistoryViewChange}
                    versions={versionCandidates}
                    loading={isLoadingVersions}
                    onClose={onCloseVersionHistoryPanel}
                    onRollback={onConfirmVersionRollback}
                    onCompare={onConfirmVersionCompare}
                    importRecords={importRecords}
                />
            )}
        </>
    );
}
