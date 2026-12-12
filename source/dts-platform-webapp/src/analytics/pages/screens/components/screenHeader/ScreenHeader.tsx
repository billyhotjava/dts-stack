// @ts-nocheck — migrated from analytics-webapp, pending unused-import cleanup
import { useState, useCallback, useMemo, useEffect, useRef } from 'react';
import { useNavigate, useParams } from 'react-router';
import { useScreen } from '../../ScreenContext';
import { CanvasToolbar } from '../CanvasToolbar';
import {
    analyticsApi,
    HttpError,
    type ScreenDetail,
    type ScreenEditLock,
    type ScreenVersion,
    type ScreenVersionDiff,
} from '../../../../api/analyticsApi';
import type { ScreenUpdateConflict } from '../ScreenConflictPanel';
import { Modal, message } from 'antd';
import { toast } from 'sonner';
import { buildScreenPayload, normalizeScreenConfig, validateScreenPayload } from '../../screenSpec';
import { deriveScreenAuthoringIssues } from '../../screenAuthoringIssues';
import { commitScreenPageDraft, materializeScreenPage } from '../../screenPageState';
import {
    buildScreenDraftRecoveryKey,
    clearScreenDraftRecovery,
    hasScreenDraftChanges,
    readScreenDraftRecovery,
    saveScreenDraftRecovery,
} from '../../screenDraftRecovery';
import { resolveScreenTheme } from '../../screenThemes';
import { resolveRouteForOpen, resolveRouteHref } from '../../../../helpers/resolveAnalyticsUrl';
import {
    ScreenHeaderMenus,
    ScreenDownloadDialog,
    type ScreenHistoryView,
    type PreviewDeviceMode,
    type ScreenHeaderPermissions,
} from './ScreenHeaderMenus';
import { ScreenHeaderNotices } from './ScreenHeaderNotices';
import { getScreenClassificationErrorMessage } from './screenClassificationError';
import { ScreenHeaderPanels } from './ScreenHeaderPanels';
import { ImportNewRevisionAction, type ImportNewRevisionHandle } from './ImportNewRevisionAction';
import { ImportRecordsTab } from '../ImportRecordsTab';
import { useScreenExportActions } from './useScreenExportActions';
import {
    buildPublishNoticeStorageKey,
    buildComponentConflictMeta,
    type PublishInfo,
} from './helpers';

const PRIMARY_BUTTON = 'header-btn h-9 min-w-[54px] shrink-0 whitespace-nowrap rounded-md border border-[var(--color-border)] px-2 text-[13px] font-medium hover:border-[var(--color-primary)] disabled:cursor-not-allowed disabled:opacity-50 sm:px-3';

interface ScreenHeaderProps {
    currentPageIndex?: number;
    onResetPageIndex?: () => void;
    authoringIssueCount?: number;
    onOpenIssuePanel?: () => void;
    onShortcutHelp: () => void;
    onOpenCanvasPreferences: () => void;
}

export function ScreenHeader({
    currentPageIndex = 0,
    onResetPageIndex,
    authoringIssueCount = 0,
    onOpenIssuePanel,
    onShortcutHelp,
    onOpenCanvasPreferences,
}: ScreenHeaderProps) {
    const navigate = useNavigate();
    const { id } = useParams<{ id: string }>();
    const {
        state,
        updateConfig,
        loadConfig,
        markBaseline,
        selectComponents,
        isSaving,
        setIsSaving,
        setEditorReadonly,
    } = useScreen();
    const { config } = state;
    const persistedConfig = useMemo(
        () => commitScreenPageDraft(config, currentPageIndex),
        [config, currentPageIndex],
    );
    const baselineConfigForCurrentPage = useMemo(
        () => materializeScreenPage(state.baselineConfig, currentPageIndex),
        [currentPageIndex, state.baselineConfig],
    );
    const hasUnsavedChanges = useMemo(
        () => hasScreenDraftChanges(baselineConfigForCurrentPage, persistedConfig),
        [baselineConfigForCurrentPage, persistedConfig],
    );
    const draftRecoveryKey = useMemo(
        () => buildScreenDraftRecoveryKey(id || config.id || 'new'),
        [config.id, id],
    );
    const recoveryPromptedKeyRef = useRef<string | null>(null);
    const importNewRevisionRef = useRef<ImportNewRevisionHandle>(null);
    const [isEditingName, setIsEditingName] = useState(false);
    const [nameValue, setNameValue] = useState(config.name);
    const [isPublishing, setIsPublishing] = useState(false);
    const [isLoadingVersions, setIsLoadingVersions] = useState(false);
    const [saveFailure, setSaveFailure] = useState<{ message: string; failedAt: number } | null>(null);
    const [lastRecoverySavedAt, setLastRecoverySavedAt] = useState<number | null>(null);
    const [showConflictPanel, setShowConflictPanel] = useState(false);
    const [showVersionComparePanel, setShowVersionComparePanel] = useState(false);
    const [historyView, setHistoryView] = useState<ScreenHistoryView | null>(null);
    const [downloadOpen, setDownloadOpen] = useState(false);
    const [downloadDevice, setDownloadDevice] = useState<PreviewDeviceMode>('auto');

    const [conflictLoading, setConflictLoading] = useState(false);
    const [lastConflict, setLastConflict] = useState<ScreenUpdateConflict | null>(null);
    const [versionDiff, setVersionDiff] = useState<ScreenVersionDiff | null>(null);
    const [versionCandidates, setVersionCandidates] = useState<ScreenVersion[]>([]);
    const [editLock, setEditLock] = useState<ScreenEditLock | null>(null);
    const [lockErrorText, setLockErrorText] = useState<string | null>(null);
    const [publishModalOpen, setPublishModalOpen] = useState(false);
    const [publishInfo, setPublishInfo] = useState<PublishInfo | null>(null);
    const menuContainerRef = useRef<HTMLDivElement | null>(null);
    const [menuOpen, setMenuOpen] = useState(false);
    const [permissions, setPermissions] = useState<ScreenHeaderPermissions>({
        canRead: true,
        canEdit: true,
        canPublish: true,
        canManage: true,
        canDelete: true,
        isOwner: true,
    });

    const lockedByOther = !!(editLock?.active && !editLock?.mine);
    const lockOwnerText = String(editLock?.ownerName || editLock?.ownerId || '其他用户');

    useEffect(() => {
        setEditorReadonly(lockedByOther);
        return () => setEditorReadonly(false);
    }, [lockedByOther, setEditorReadonly]);

    useEffect(() => {
        if (!hasUnsavedChanges || lockedByOther) {
            return;
        }
        const handleBeforeUnload = (event: BeforeUnloadEvent) => {
            event.preventDefault();
            event.returnValue = '';
        };
        window.addEventListener('beforeunload', handleBeforeUnload);
        return () => window.removeEventListener('beforeunload', handleBeforeUnload);
    }, [hasUnsavedChanges, lockedByOther]);

    useEffect(() => {
        if (lockedByOther) {
            return;
        }
        if (!hasUnsavedChanges) {
            try {
                clearScreenDraftRecovery(draftRecoveryKey);
                setLastRecoverySavedAt(null);
            } catch {
                // ignore local cache failures
            }
            return;
        }
        const timer = window.setTimeout(() => {
            try {
                const savedAt = Date.now();
                saveScreenDraftRecovery(draftRecoveryKey, {
                    screenId: String(id || config.id || 'new'),
                    savedAt,
                    config: persistedConfig,
                });
                setLastRecoverySavedAt(savedAt);
            } catch {
                // ignore quota/private-mode failures
            }
        }, 800);
        return () => window.clearTimeout(timer);
    }, [config.id, draftRecoveryKey, hasUnsavedChanges, id, lockedByOther, persistedConfig]);

    useEffect(() => {
        const isExistingScreenReady = !id || String(config.id || '') === String(id);
        if (!isExistingScreenReady || lockedByOther || hasUnsavedChanges) {
            return;
        }
        if (recoveryPromptedKeyRef.current === draftRecoveryKey) {
            return;
        }
        recoveryPromptedKeyRef.current = draftRecoveryKey;
        let recovered;
        try {
            recovered = readScreenDraftRecovery(draftRecoveryKey);
        } catch {
            clearScreenDraftRecovery(draftRecoveryKey);
            return;
        }
        if (!recovered || !hasScreenDraftChanges(persistedConfig, recovered.config)) {
            clearScreenDraftRecovery(draftRecoveryKey);
            return;
        }
        const savedAt = new Date(recovered.savedAt).toLocaleString();
        Modal.confirm({
            title: '发现未保存的本地草稿',
            content: `检测到 ${savedAt} 自动保存的编辑内容，是否恢复到编辑器？`,
            okText: '恢复草稿',
            cancelText: '丢弃草稿',
            onOk: () => {
                updateConfig(recovered.config);
                toast.success('已恢复本地草稿');
            },
            onCancel: () => {
                clearScreenDraftRecovery(draftRecoveryKey);
            },
        });
    }, [config.id, draftRecoveryKey, hasUnsavedChanges, id, lockedByOther, persistedConfig, updateConfig]);

    useEffect(() => {
        if (!id || typeof window === 'undefined') {
            setPublishInfo(null);
            return;
        }
        try {
            const raw = window.localStorage.getItem(buildPublishNoticeStorageKey(id));
            if (!raw) {
                setPublishInfo(null);
                return;
            }
            const parsed = JSON.parse(raw) as PublishInfo;
            if (!parsed || String(parsed.screenId || '') !== String(id)) {
                setPublishInfo(null);
                return;
            }
            setPublishInfo(parsed);
        } catch {
            setPublishInfo(null);
        }
    }, [id]);

    useEffect(() => {
        if (!id || typeof window === 'undefined') {
            return;
        }
        const key = buildPublishNoticeStorageKey(id);
        if (!publishInfo || String(publishInfo.screenId || '') !== String(id)) {
            window.localStorage.removeItem(key);
            return;
        }
        window.localStorage.setItem(key, JSON.stringify(publishInfo));
    }, [id, publishInfo]);

    useEffect(() => {
        if (!menuOpen) {
            return;
        }
        const handlePointerDown = (event: MouseEvent) => {
            const node = menuContainerRef.current;
            if (!node) {
                return;
            }
            if (!node.contains(event.target as Node)) {
                setMenuOpen(false);
            }
        };
        const handleEscape = (event: KeyboardEvent) => {
            if (event.key === 'Escape') {
                setMenuOpen(false);
            }
        };
        window.addEventListener('mousedown', handlePointerDown);
        window.addEventListener('keydown', handleEscape);
        return () => {
            window.removeEventListener('mousedown', handlePointerDown);
            window.removeEventListener('keydown', handleEscape);
        };
    }, [menuOpen]);

    useEffect(() => {
        if (!id) {
            setPermissions({ canRead: true, canEdit: true, canPublish: true, canManage: true, canDelete: true, isOwner: true });
            return;
        }
        let cancelled = false;
        analyticsApi.getScreen(id, { mode: 'draft', fallbackDraft: true })
            .then((screen) => {
                if (cancelled) return;
                setPermissions({
                    canRead: screen.canRead !== false,
                    canEdit: screen.canEdit !== false,
                    canPublish: screen.canPublish !== false,
                    canManage: screen.canManage !== false,
                    canDelete: (screen as Record<string, unknown>).canDelete !== false,
                    isOwner: (screen as Record<string, unknown>).isOwner === true,
                });
            })
            .catch(() => {
                if (!cancelled) {
                    setPermissions({ canRead: true, canEdit: true, canPublish: true, canManage: false, canDelete: false, isOwner: false });
                }
            });
        return () => {
            cancelled = true;
        };
    }, [id]);

    const refreshLockState = useCallback(async () => {
        if (!id || !permissions.canRead) {
            setEditLock(null);
            return;
        }
        try {
            const lock = await analyticsApi.getScreenEditLock(id);
            setEditLock(lock);
            if (!lock?.active || lock.mine) {
                setLockErrorText(null);
            }
        } catch {
            // keep lock workflow non-blocking
        }
    }, [id, permissions.canRead]);

    useEffect(() => {
        if (!id || !permissions.canRead) {
            setEditLock(null);
            return;
        }
        void refreshLockState();
    }, [id, permissions.canRead, refreshLockState]);

    useEffect(() => {
        if (!id || !permissions.canEdit) {
            return;
        }
        let cancelled = false;
        const bootstrap = async () => {
            try {
                const lock = await analyticsApi.acquireScreenEditLock(id, { ttlSeconds: 120 });
                if (!cancelled) {
                    setEditLock(lock);
                    setLockErrorText(null);
                }
            } catch (error) {
                if (cancelled) return;
                if (error instanceof HttpError) {
                    try {
                        const payload = JSON.parse(error.bodyText) as { lock?: ScreenEditLock; message?: string };
                        if (payload?.lock) {
                            setEditLock(payload.lock);
                        } else {
                            void refreshLockState();
                        }
                        setLockErrorText(payload?.message || error.message);
                    } catch {
                        setLockErrorText(error.message);
                        void refreshLockState();
                    }
                } else {
                    setLockErrorText(error instanceof Error ? error.message : '编辑锁申请失败');
                    void refreshLockState();
                }
            }
        };
        bootstrap();
        return () => {
            cancelled = true;
        };
    }, [id, permissions.canEdit, refreshLockState]);

    useEffect(() => {
        if (!id || !permissions.canEdit || !editLock?.mine) {
            return;
        }
        const timer = window.setInterval(async () => {
            try {
                const lock = await analyticsApi.heartbeatScreenEditLock(id, { ttlSeconds: 120 });
                setEditLock(lock);
            } catch {
                await refreshLockState();
            }
        }, 45000);
        return () => window.clearInterval(timer);
    }, [id, permissions.canEdit, editLock?.mine, refreshLockState]);

    useEffect(() => {
        if (!id || !permissions.canRead || editLock?.mine) {
            return;
        }
        const timer = window.setInterval(() => {
            void refreshLockState();
        }, 30000);
        return () => window.clearInterval(timer);
    }, [id, permissions.canRead, editLock?.mine, refreshLockState]);

    useEffect(() => {
        if (!id) return;
        const release = () => {
            if (editLock?.mine) {
                void analyticsApi.releaseScreenEditLock(id).catch(() => undefined);
            }
        };
        window.addEventListener('beforeunload', release);
        return () => {
            window.removeEventListener('beforeunload', release);
            release();
        };
    }, [id, editLock?.mine]);

    const applyScreenDetail = useCallback((screen: ScreenDetail) => {
        const normalized = normalizeScreenConfig(screen, { id: screen.id });
        if (normalized.warnings.length > 0) {
            console.warn('[screen-spec] normalized with warnings:', normalized.warnings);
        }
        const resolvedTheme = resolveScreenTheme(normalized.config.theme, normalized.config.backgroundColor);
        loadConfig({ ...normalized.config, theme: resolvedTheme });
    }, [loadConfig]);

    const handleNameClick = () => {
        setNameValue(config.name);
        setIsEditingName(true);
    };

    const handleNameBlur = () => {
        setIsEditingName(false);
        if (nameValue.trim() && nameValue !== config.name) {
            updateConfig({ name: nameValue.trim() });
        }
    };

    const handleNameKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
        if (e.key === 'Enter') {
            handleNameBlur();
        } else if (e.key === 'Escape') {
            setIsEditingName(false);
            setNameValue(config.name);
        }
    };

    const saveScreen = useCallback(async (): Promise<string | number | undefined> => {
        if (isSaving) return id;

        setIsSaving(true);
        try {
            const payload = buildScreenPayload(persistedConfig);
            const baseline = state.baselineConfig;
            if (id && baseline?.updatedAt) {
                payload._conflict = buildComponentConflictMeta(baseline);
            }
            const validation = validateScreenPayload(payload);
            if (validation.errors.length > 0) {
                throw new Error(`配置校验失败：${validation.errors.join('；')}`);
            }
            if (validation.warnings.length > 0) {
                console.warn('[screen-spec] save payload warnings:', validation.warnings);
            }

            if (id) {
                // classification 只表示人工密级下限，必须走专属 PATCH 端点。
                // 后端按所有展示数据最高密级重新派生有效密级，并拒绝降低。
                const upper = (v: unknown): string | null => {
                    if (typeof v !== 'string') return null;
                    const t = v.trim().toUpperCase();
                    return t === 'PUBLIC' || t === 'INTERNAL' || t === 'SECRET' || t === 'CONFIDENTIAL' ? t : null;
                };
                const baseClassification = upper((baseline as { classification?: string | null } | undefined)?.classification);
                const nextClassification = upper(persistedConfig.classification);
                if (nextClassification && nextClassification !== baseClassification) {
                    try {
                        await analyticsApi.updateScreenClassification(id, nextClassification);
                    } catch (err) {
                        if (err instanceof HttpError) {
                            throw new Error(getScreenClassificationErrorMessage(err));
                        }
                        throw err;
                    }
                }

                const updated = await analyticsApi.updateScreen(id, payload);
                const normalized = normalizeScreenConfig(updated, { id: updated.id });
                const resolvedTheme = resolveScreenTheme(normalized.config.theme, normalized.config.backgroundColor);
                const synced = materializeScreenPage({ ...normalized.config, theme: resolvedTheme }, currentPageIndex);
                updateConfig(synced);
                markBaseline(synced);
                clearScreenDraftRecovery(draftRecoveryKey);
                return id;
            }

            const result = await analyticsApi.createScreen(payload);
            clearScreenDraftRecovery(draftRecoveryKey);
            if (result.id) {
                navigate(`/bi/screens/${result.id}/edit`, { replace: true });
            }
            return result.id;
        } finally {
            setIsSaving(false);
        }
    }, [currentPageIndex, draftRecoveryKey, id, isSaving, markBaseline, navigate, persistedConfig, setIsSaving, state.baselineConfig, updateConfig]);

    const handleLockHttpError = useCallback((error: unknown, fallbackMessage: string): string => {
        if (error instanceof HttpError && error.code === 'SCREEN_EDIT_LOCKED') {
            let detail = fallbackMessage;
            try {
                const payload = JSON.parse(error.bodyText) as { message?: string; lock?: ScreenEditLock };
                if (payload?.lock) {
                    setEditLock(payload.lock);
                    const owner = String(payload.lock.ownerName || payload.lock.ownerId || '其他用户');
                    detail = `当前由 ${owner} 持有编辑锁，请稍后重试`;
                } else {
                    void refreshLockState();
                }
                setLockErrorText(payload?.message || detail);
            } catch {
                setLockErrorText(error.message);
                void refreshLockState();
                detail = error.message || fallbackMessage;
            }
            return detail;
        }
        if (error instanceof Error && error.message) {
            return error.message;
        }
        return fallbackMessage;
    }, [refreshLockState]);

    const handleUpdateConflictError = useCallback((error: unknown, fallbackMessage: string): string => {
        if (!(error instanceof HttpError) || error.code !== 'SCREEN_UPDATE_CONFLICT') {
            return fallbackMessage;
        }
        let detail = fallbackMessage;
        try {
            const payload = JSON.parse(error.bodyText) as {
                code?: string;
                message?: string;
                componentIds?: unknown;
                fields?: unknown;
            };
            const next: ScreenUpdateConflict = {
                code: String(payload?.code || 'SCREEN_UPDATE_CONFLICT'),
                message: String(payload?.message || '检测到并发编辑冲突'),
                componentIds: Array.isArray(payload?.componentIds)
                    ? payload.componentIds.map((item) => String(item || '').trim()).filter(Boolean)
                    : [],
                fields: Array.isArray(payload?.fields)
                    ? payload.fields.map((item) => String(item || '').trim()).filter(Boolean)
                    : [],
            };
            setLastConflict(next);
            if (next.componentIds.length > 0) {
                selectComponents(next.componentIds);
            }
            setShowConflictPanel(true);
            detail = next.message || fallbackMessage;
        } catch {
            setLastConflict({
                code: 'SCREEN_UPDATE_CONFLICT',
                message: error.message || fallbackMessage,
                componentIds: [],
                fields: [],
            });
            setShowConflictPanel(true);
            detail = error.message || fallbackMessage;
        }
        return detail;
    }, [selectComponents]);

    const handleReloadLatestDraft = useCallback(async () => {
        if (!id) return;
        setConflictLoading(true);
        try {
            const latest = await analyticsApi.getScreen(id, { mode: 'draft', fallbackDraft: true });
            applyScreenDetail(latest);
            setShowConflictPanel(false);
        } catch (error) {
            const message = error instanceof Error ? error.message : '重载最新草稿失败';
            toast.error(message);
        } finally {
            setConflictLoading(false);
        }
    }, [applyScreenDetail, id]);

    const handleSave = useCallback(async () => {
        try {
            const screenId = await saveScreen();
            setSaveFailure(null);
            return screenId;
        } catch (error) {
            console.error('Failed to save screen:', error);
            const message = error instanceof HttpError && error.code === 'SCREEN_UPDATE_CONFLICT'
                ? handleUpdateConflictError(error, '保存失败，存在并发冲突')
                : handleLockHttpError(error, '保存失败');
            setSaveFailure({ message, failedAt: Date.now() });
            toast.error(message);
        }
    }, [handleLockHttpError, handleUpdateConflictError, saveScreen]);

    useEffect(() => {
        const isTypingTarget = (target: EventTarget | null): boolean => {
            const node = target as HTMLElement | null;
            if (!node) return false;
            const tag = node.tagName;
            if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
            return node.isContentEditable;
        };
        const handleKeyDown = (event: KeyboardEvent) => {
            const hotkey = event.ctrlKey || event.metaKey;
            if (!hotkey || event.key.toLowerCase() !== 's') {
                return;
            }
            if (isTypingTarget(event.target)) {
                return;
            }
            event.preventDefault();
            if (isSaving || !permissions.canEdit || lockedByOther) {
                return;
            }
            void handleSave();
        };
        window.addEventListener('keydown', handleKeyDown);
        return () => window.removeEventListener('keydown', handleKeyDown);
    }, [handleSave, isSaving, lockedByOther, permissions.canEdit]);

    const handlePublish = useCallback(async () => {
        if (isPublishing) return;
        const blockingIssues = deriveScreenAuthoringIssues(persistedConfig)
            .filter((issue) => issue.level === 'blocker');
        if (blockingIssues.length > 0) {
            if (onOpenIssuePanel) onOpenIssuePanel();
            toast.error(`发布检查未通过，请先处理 ${blockingIssues.length} 项问题`);
            return;
        }
        setIsPublishing(true);
        try {
            const screenId = await saveScreen();
            if (!screenId) {
                toast.error('请先保存大屏');
                return;
            }
            const result = await analyticsApi.publishScreen(screenId);
            const warmup = result.warmup;
            const versionNo = result.version && result.version.versionNo != null ? result.version.versionNo : '-';
            let warmupText = '';
            if (warmup) {
                warmupText = '\nWarmup: 总计 '
                    + (warmup.totalDatabaseSources || 0)
                    + '，成功 ' + (warmup.warmed || 0)
                    + '，跳过 ' + (warmup.skipped || 0)
                    + '，失败 ' + (warmup.failed || 0);
            }
            const previewUrl = resolveRouteHref(`/bi/screens/${encodeURIComponent(String(screenId))}/preview`);
            let publicUrl: string | null = null;
            try {
                const policy = await analyticsApi.createScreenPublicLink(screenId, {});
                if (policy?.uuid) {
                    publicUrl = resolveRouteHref(`/bi/public/screen/${policy.uuid}`);
                }
            } catch (linkError) {
                console.warn('Publish succeeded but creating public link failed:', linkError);
            }
            setPublishInfo({
                screenId,
                versionNo,
                previewUrl,
                publicUrl: publicUrl ?? undefined,
                warmupText: warmupText || undefined,
            });
            setPublishModalOpen(true);
            toast.success('发布成功，版本 v' + versionNo + warmupText);
        } catch (error) {
            console.error('Failed to publish screen:', error);
            const message = error instanceof HttpError && error.code === 'SCREEN_UPDATE_CONFLICT'
                ? handleUpdateConflictError(error, '发布失败，存在并发冲突')
                : handleLockHttpError(error, '发布失败');
            toast.error(message);
        } finally {
            setIsPublishing(false);
        }
    }, [handleLockHttpError, handleUpdateConflictError, isPublishing, onOpenIssuePanel, persistedConfig, saveScreen]);

    useEffect(() => {
        if (!id || !permissions.canRead || publishInfo) {
            return;
        }
        let cancelled = false;
        const hydratePublishedNotice = async () => {
            try {
                const published = await analyticsApi.getScreen(id, { mode: 'published' });
                if (cancelled) {
                    return;
                }
                const versionNo = Number(published?.publishedVersionNo || 0);
                if (versionNo <= 0) {
                    return;
                }
                setPublishInfo({
                    screenId: id,
                    versionNo,
                    previewUrl: resolveRouteHref(`/bi/screens/${encodeURIComponent(String(id))}/preview`),
                    publicUrl: undefined,
                    warmupText: '',
                });
            } catch {
                // no published version or no permission, keep silent
            }
        };
        void hydratePublishedNotice();
        return () => {
            cancelled = true;
        };
    }, [id, permissions.canRead, publishInfo]);

    const handleVersionHistory = async (view: ScreenHistoryView) => {
        setHistoryView(view);
        if (view === 'imports' || isLoadingVersions) return;

        setVersionCandidates([]);
        setIsLoadingVersions(true);
        try {
            setVersionCandidates(await analyticsApi.listScreenVersions(id));
        } catch (error) {
            toast.error(handleLockHttpError(error, '加载版本历史失败'));
            setHistoryView(current => current === 'versions' ? null : current);
        } finally {
            setIsLoadingVersions(false);
        }
    };

    const handleConfirmVersionRollback = useCallback(async (versionId: string) => {
        if (!id || !permissions.canPublish || lockedByOther) return;
        setIsLoadingVersions(true);
        try {
            const result = await analyticsApi.rollbackScreenVersion(id, versionId);
            if (result?.screen) {
                applyScreenDetail(result.screen);
            }
            setHistoryView(null);
            toast.success('回滚成功，已切换草稿与发布版本');
        } catch (error) {
            console.error('Failed to rollback version:', error);
            const message = handleLockHttpError(error, '回滚失败');
            toast.error(message);
        } finally {
            setIsLoadingVersions(false);
        }
    }, [applyScreenDetail, handleLockHttpError, id, lockedByOther, permissions.canPublish]);

    const handleConfirmVersionCompare = useCallback(async (fromVersionId: string, toVersionId: string) => {
        if (!id) return;
        setIsLoadingVersions(true);
        try {
            const diff = await analyticsApi.compareScreenVersions(id, fromVersionId, toVersionId);
            setVersionDiff(diff);
            setHistoryView(null);
            setShowVersionComparePanel(true);
        } catch (error) {
            console.error('Failed to compare versions:', error);
            toast.error('版本对比失败');
        } finally {
            setIsLoadingVersions(false);
        }
    }, [id]);

    const handlePreview = async () => {
        const previewUrl = (screenId: string | number) =>
            resolveRouteForOpen(`/bi/screens/${encodeURIComponent(String(screenId))}/preview?mode=draft`);
        if (id && !hasUnsavedChanges) {
            window.open(previewUrl(id), '_blank', 'noopener,noreferrer');
            return;
        }
        if (!permissions.canEdit || lockedByOther || isSaving ||
            !window.confirm('草稿有未保存的改动。保存草稿后打开预览？')) return;

        const popup = window.open('about:blank', '_blank');
        if (!popup) {
            toast.error('请允许弹窗后再预览');
            return;
        }
        popup.opener = null;
        const screenId = await handleSave();
        if (screenId) popup.location.replace(previewUrl(screenId));
        else popup.close();
    };

    useEffect(() => {
        const isTypingTarget = (target: EventTarget | null): boolean => {
            const node = target as HTMLElement | null;
            if (!node) return false;
            const tag = node.tagName;
            if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
            return node.isContentEditable;
        };
        const handleKeyDown = (event: KeyboardEvent) => {
            const hotkey = event.ctrlKey || event.metaKey;
            if (!hotkey || !event.shiftKey || event.key.toLowerCase() !== 'p') {
                return;
            }
            if (isTypingTarget(event.target)) {
                return;
            }
            event.preventDefault();
            handlePreview();
        };
        window.addEventListener('keydown', handleKeyDown);
        return () => window.removeEventListener('keydown', handleKeyDown);
    }, [handlePreview]);

    const { handleExportPng, handleExportPdf } = useScreenExportActions({
        id,
        persistedConfig,
        currentPageId: persistedConfig.pages?.[currentPageIndex]?.id,
        previewDeviceMode: downloadDevice,
        screenName: config.name,
    });

    const handleBack = () => {
        if (hasUnsavedChanges && !window.confirm('当前大屏有未保存改动，确认返回列表并放弃这些改动？')) {
            return;
        }
        navigate('/bi/screens');
    };

    return (
        <>
            <div className="designer-command-bar flex flex-wrap items-center gap-x-2 gap-y-1 px-3 py-1.5 min-h-[52px] bg-[var(--color-surface-secondary)] border-b border-[var(--color-border)] shrink-0 relative z-[1200]">
                <div className="designer-command-title flex min-w-0 flex-1 items-center gap-2.5">
                    <button type="button" className="header-btn back-btn flex items-center gap-1.5 px-4 py-2 border-0 bg-transparent text-[var(--color-text-secondary)] text-[13px] font-medium cursor-pointer whitespace-nowrap shrink-0 rounded-md transition-all duration-200 hover:text-[var(--color-text-primary)] hover:bg-[var(--color-surface-hover)]" onClick={handleBack} title="返回列表">
                        ← 返回
                    </button>
                    <div className="flex items-center min-w-0">
                        <div className="flex items-center min-w-0">
                            {isEditingName ? (
                                <input
                                    type="text"
                                    className="text-base font-semibold text-[var(--color-text-primary)] bg-[var(--color-surface)] border border-[var(--color-primary)] rounded px-2 py-1 outline-none w-52 min-w-0"
                                    value={nameValue}
                                    onChange={(e) => setNameValue(e.target.value)}
                                    onBlur={handleNameBlur}
                                    onKeyDown={handleNameKeyDown}
                                    autoFocus
                                />
                            ) : (
                                <span className="text-base font-semibold text-[var(--color-text-primary)] cursor-pointer px-2 py-1 rounded transition-[background] duration-200 max-w-[min(42vw,420px)] overflow-hidden text-ellipsis whitespace-nowrap hover:bg-[var(--color-surface-hover)]" onClick={handleNameClick} title="点击编辑名称">
                                    {config.name}
                                </span>
                            )}
                            {hasUnsavedChanges && (
                                <span
                                    className="ml-1 shrink-0 rounded border px-1.5 py-0.5 text-[11px]"
                                    style={{
                                        color: '#fbbf24',
                                        borderColor: 'rgba(251,191,36,0.45)',
                                        background: 'rgba(251,191,36,0.10)',
                                    }}
                                    title="当前大屏存在未保存改动，本地恢复点会自动更新"
                                >
                                    未保存
                                </span>
                            )}
                        </div>
                    </div>
                </div>

                <div className="designer-command-tools">
                    <CanvasToolbar showZoom={false} />
                </div>
                <div className="designer-command-actions ml-auto flex shrink-0 items-center justify-end gap-1 sm:gap-2">
                    <button type="button" className={PRIMARY_BUTTON} onClick={() => void handlePreview()}
                        disabled={!permissions.canRead || isSaving || (hasUnsavedChanges && lockedByOther)}
                        title={hasUnsavedChanges && lockedByOther ? `当前由 ${lockOwnerText} 持有编辑锁，无法保存改动` : '预览已保存的草稿'}>
                        预览草稿
                    </button>
                    <button type="button" className={PRIMARY_BUTTON}
                        style={{ background: 'var(--color-primary)', borderColor: 'var(--color-primary)', color: 'white' }}
                        data-testid="analytics-screen-primary-action-button"
                        onClick={() => void handleSave()} disabled={isSaving || !permissions.canEdit || lockedByOther}
                        title={lockedByOther ? `当前由 ${lockOwnerText} 持有编辑锁` : '保存草稿'}>
                        {isSaving ? '保存中…' : '保存草稿'}
                    </button>
                    {id && (
                        <button type="button" className={PRIMARY_BUTTON} onClick={() => void handlePublish()}
                            disabled={isPublishing || !permissions.canPublish || lockedByOther}
                            title={lockedByOther ? `当前由 ${lockOwnerText} 持有编辑锁` : '发布当前草稿'}>
                            {isPublishing ? '发布中…' : '发布'}
                        </button>
                    )}
                    <ScreenHeaderMenus
                        menuContainerRef={menuContainerRef} open={menuOpen}
                        onToggle={() => setMenuOpen(open => !open)} onClose={() => setMenuOpen(false)}
                        canImport={!!id && permissions.canEdit && !lockedByOther}
                        canReadScreen={!!id && permissions.canRead} canDownload={!!id && permissions.canRead}
                        authoringIssueCount={authoringIssueCount} onOpenIssuePanel={onOpenIssuePanel}
                        onImport={() => importNewRevisionRef.current?.open()}
                        onDownload={() => setDownloadOpen(true)} onOpenHistory={handleVersionHistory}
                        onShortcutHelp={onShortcutHelp} onOpenCanvasPreferences={onOpenCanvasPreferences}
                    />
                </div>
            </div>
            <ScreenHeaderNotices
                lockedByOther={lockedByOther}
                lockOwnerText={lockOwnerText}
                lockErrorText={lockErrorText}
                saveFailure={saveFailure}
                hasUnsavedChanges={hasUnsavedChanges}
                lastRecoverySavedAt={lastRecoverySavedAt}
                hasClassification={!!config.classification}
                canEdit={permissions.canEdit}
                isSaving={isSaving}
                onRetrySave={handleSave}
            />

            <ScreenDownloadDialog open={downloadOpen} device={downloadDevice} onDeviceChange={setDownloadDevice}
                onClose={() => setDownloadOpen(false)} onDownload={format => {
                    setDownloadOpen(false);
                    // Close the dialog before capturing the editor canvas.
                    window.setTimeout(() => void (format === 'png' ? handleExportPng() : handleExportPdf()), 0);
                }} />
            <ImportNewRevisionAction
                ref={importNewRevisionRef}
                screenId={id}
                config={persistedConfig}
                hasUnsavedChanges={hasUnsavedChanges}
                onSave={handleSave}
                onLoadScreen={applyScreenDetail}
            />
            <ScreenHeaderPanels
                publishModalOpen={publishModalOpen}
                onClosePublishModal={() => setPublishModalOpen(false)}
                publishInfo={publishInfo}
                isOwner={permissions.isOwner}
                showConflictPanel={showConflictPanel}
                lastConflict={lastConflict}
                conflictLoading={conflictLoading}
                onCloseConflictPanel={() => setShowConflictPanel(false)}
                onReloadLatestDraft={handleReloadLatestDraft}
                onSelectConflictComponents={(ids) => {
                    const idSet = new Set((config.components ?? []).map((item) => item.id));
                    const filtered = ids.filter((item) => idSet.has(item));
                    selectComponents(filtered);
                }}
                showVersionComparePanel={showVersionComparePanel}
                versionDiff={versionDiff}
                onCloseVersionComparePanel={() => setShowVersionComparePanel(false)}
                versionCandidates={versionCandidates}
                isLoadingVersions={isLoadingVersions}
                onConfirmVersionCompare={handleConfirmVersionCompare}
                onConfirmVersionRollback={permissions.canPublish && !lockedByOther ? handleConfirmVersionRollback : undefined}
                historyView={historyView}
                onHistoryViewChange={handleVersionHistory}
                onCloseVersionHistoryPanel={() => setHistoryView(null)}
                importRecords={id ? (
                    <ImportRecordsTab
                        screenId={id}
                        hasUnsavedChanges={hasUnsavedChanges}
                        canRevert={permissions.canEdit && !lockedByOther}
                        onSave={handleSave}
                        onLoadScreen={applyScreenDetail}
                    />
                ) : undefined}
            />
        </>
    );
}
