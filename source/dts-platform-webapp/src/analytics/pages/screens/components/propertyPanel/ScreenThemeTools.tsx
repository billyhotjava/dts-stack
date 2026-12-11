import { useRef, useState, type ChangeEvent } from 'react';
import { toast } from 'sonner';
import { useScreen } from '../../ScreenContext';
import { applyThemeToComponents, getThemeTokens, type ThemeComponentApplyMode } from '../../screenThemes';
import { THEME_OPTIONS } from '../screenHeader/helpers';

export function ScreenThemeTools() {
    const { state, updateConfig, editorReadonly } = useScreen();
    const { config } = state;
    const [applyMode, setApplyMode] = useState<ThemeComponentApplyMode>('safe');
    const fileInput = useRef<HTMLInputElement>(null);

    const downloadTheme = () => {
        const payload = {
            schema: 'dts.screen-theme-pack',
            version: 1,
            name: config.name,
            theme: config.theme || 'legacy-dark',
            customTheme: config.customTheme || null,
            backgroundColor: config.backgroundColor,
            backgroundImage: config.backgroundImage || null,
            applyToComponents: true,
            componentStyleMode: applyMode,
            exportedAt: new Date().toISOString(),
        };
        const url = URL.createObjectURL(new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' }));
        const link = document.createElement('a');
        link.href = url;
        link.download = `theme-pack-${new Date().toISOString().slice(0, 10)}.json`;
        document.body.appendChild(link);
        link.click();
        link.remove();
        URL.revokeObjectURL(url);
    };

    const importTheme = async (event: ChangeEvent<HTMLInputElement>) => {
        const file = event.target.files?.[0];
        event.target.value = '';
        if (!file || editorReadonly) return;

        let raw: {
            schema?: string;
            theme?: string;
            customTheme?: typeof config.customTheme;
            backgroundColor?: string;
            backgroundImage?: string;
            applyToComponents?: boolean;
            componentStyleMode?: string;
        };
        try {
            raw = JSON.parse(await file.text());
        } catch (error) {
            toast.error(error instanceof SyntaxError ? '主题包格式不正确' : '无法读取主题包');
            return;
        }
        if (!raw || typeof raw !== 'object' || Array.isArray(raw) ||
            (raw.schema && raw.schema !== 'dts.screen-theme-pack')) {
            toast.error('请选择 DTS 主题包');
            return;
        }
        const theme = THEME_OPTIONS.find(option => option.value === raw.theme)?.value ?? config.theme;
        const customTheme = raw.customTheme && typeof raw.customTheme === 'object' && !Array.isArray(raw.customTheme)
            ? raw.customTheme : config.customTheme;
        const backgroundColor = typeof raw.backgroundColor === 'string' && raw.backgroundColor.trim()
            ? raw.backgroundColor.trim() : getThemeTokens(theme, customTheme).canvasBackground;
        const backgroundImage = typeof raw.backgroundImage === 'string' ? raw.backgroundImage.trim() || undefined : undefined;
        const mode = raw.componentStyleMode === 'safe' ? 'safe' : 'force';
        const apply = raw.applyToComponents !== false &&
            window.confirm(`是否同时将主题应用到现有组件？${mode === 'force' ? '组件已有样式会被覆盖。' : '仅补齐未设置的样式。'}`);
        updateConfig({
            theme, customTheme, backgroundColor, backgroundImage,
            ...(apply ? { components: applyThemeToComponents(config.components, theme, mode, customTheme) } : {}),
        });
    };

    return (
        <div className="mb-3 grid gap-2">
            <div className="flex flex-wrap items-center gap-2">
                <select className="property-input" aria-label="应用主题的范围" value={applyMode} disabled={editorReadonly}
                    onChange={event => setApplyMode(event.target.value === 'force' ? 'force' : 'safe')}>
                    <option value="safe">仅补齐未设置样式</option>
                    <option value="force">覆盖已有组件样式</option>
                </select>
                <button type="button" className="property-btn-small" disabled={editorReadonly} onClick={() => {
                    if (applyMode === 'force' && !window.confirm('将覆盖现有组件的主题样式，确定继续？')) return;
                    updateConfig({ components: applyThemeToComponents(config.components, config.theme, applyMode, config.customTheme) });
                }}>应用到现有组件</button>
            </div>
            <div className="flex flex-wrap gap-2">
                <button type="button" className="property-btn-small" disabled={editorReadonly} onClick={() => fileInput.current?.click()}>
                    导入主题包
                </button>
                <button type="button" className="property-btn-small" onClick={downloadTheme}>导出主题包</button>
            </div>
            <input ref={fileInput} type="file" accept=".json,application/json" hidden onChange={importTheme} />
        </div>
    );
}
