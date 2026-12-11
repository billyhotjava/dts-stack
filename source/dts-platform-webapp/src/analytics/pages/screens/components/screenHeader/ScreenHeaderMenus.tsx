import type { Ref } from 'react';
import { Button, Modal } from 'antd';
import { HeaderMenu } from './HeaderMenu';

export type PreviewDeviceMode = 'auto' | 'pc' | 'tablet' | 'mobile';
export type ScreenHistoryView = 'versions' | 'imports';

export interface ScreenHeaderPermissions {
    canRead: boolean;
    canEdit: boolean;
    canPublish: boolean;
    canManage: boolean;
    canDelete: boolean;
    isOwner: boolean;
}

interface ScreenHeaderMenusProps {
    menuContainerRef: Ref<HTMLDivElement>;
    open: boolean;
    onToggle: () => void;
    onClose: () => void;
    canImport: boolean;
    canReadScreen: boolean;
    canDownload: boolean;
    authoringIssueCount: number;
    onImport: () => void;
    onDownload: () => void;
    onOpenHistory: (view: ScreenHistoryView) => void;
    onOpenIssuePanel?: () => void;
    onShortcutHelp: () => void;
    onOpenCanvasPreferences: () => void;
}

const MENU_ITEM = 'header-btn h-8 rounded-md px-2.5 text-left text-sm hover:bg-[var(--color-surface-hover)] disabled:cursor-not-allowed disabled:opacity-50';

export function ScreenHeaderMenus({
    menuContainerRef, open, onToggle, onClose, canImport, canReadScreen, canDownload,
    authoringIssueCount, onImport, onDownload, onOpenHistory, onOpenIssuePanel, onShortcutHelp, onOpenCanvasPreferences,
}: ScreenHeaderMenusProps) {
    return (
        <div ref={menuContainerRef} className="shrink-0">
            <HeaderMenu label="更多" open={open} onToggle={onToggle}>
                <button type="button" className={MENU_ITEM} disabled={!canImport} onClick={() => { onClose(); onImport(); }}>
                    导入新版到当前草稿…
                </button>
                <button type="button" className={MENU_ITEM} disabled={!canDownload} onClick={() => { onClose(); onDownload(); }}>
                    下载图片或 PDF…
                </button>
                <div className="border-t border-[var(--color-border)]" />
                <button type="button" className={MENU_ITEM} disabled={!canReadScreen} onClick={() => { onClose(); onOpenHistory('versions'); }}>
                    版本历史
                </button>
                <button type="button" className={MENU_ITEM} disabled={!canReadScreen} onClick={() => { onClose(); onOpenHistory('imports'); }}>
                    导入记录
                </button>
                {onOpenIssuePanel && (
                    <button type="button" className={MENU_ITEM} onClick={() => { onClose(); onOpenIssuePanel(); }}>
                        发布检查{authoringIssueCount > 0 ? `（${authoringIssueCount}）` : ''}
                    </button>
                )}
                <button type="button" className={`${MENU_ITEM} min-[901px]:hidden`} onClick={() => { onClose(); onOpenCanvasPreferences(); }}>
                    画布偏好
                </button>
                <button type="button" className={MENU_ITEM} onClick={() => { onClose(); onShortcutHelp(); }}>
                    快捷键
                </button>
            </HeaderMenu>
        </div>
    );
}

export function ScreenDownloadDialog({ open, device, onDeviceChange, onClose, onDownload }: {
    open: boolean;
    device: PreviewDeviceMode;
    onDeviceChange: (device: PreviewDeviceMode) => void;
    onClose: () => void;
    onDownload: (format: 'png' | 'pdf') => void;
}) {
    return (
        <Modal open={open} title="下载图片或 PDF" onCancel={onClose} width={420}
            footer={[
                <Button key="png" type="primary" onClick={() => onDownload('png')}>下载 PNG</Button>,
                <Button key="pdf" onClick={() => onDownload('pdf')}>下载 PDF</Button>,
            ]}>
            <p className="text-text-secondary">下载当前编辑页的画面。</p>
            <label className="flex items-center gap-3">
                设备
                <select aria-label="下载设备" className="zoom-select" value={device}
                    onChange={event => onDeviceChange(event.target.value as PreviewDeviceMode)}>
                    <option value="auto">自动</option>
                    <option value="pc">桌面</option>
                    <option value="tablet">平板</option>
                    <option value="mobile">手机</option>
                </select>
            </label>
        </Modal>
    );
}
