import { useState } from 'react';
import { Popover } from 'antd';
import { findScreenIcon, SCREEN_ICON_CATEGORIES, searchScreenIcons } from '../../materials/screenIcons';

export function IconPickerField({ value, onChange }: { value: unknown; onChange: (value: unknown) => void }) {
    const [open, setOpen] = useState(false);
    const [query, setQuery] = useState('');
    const [category, setCategory] = useState(() => (
        SCREEN_ICON_CATEGORIES.find((item) => item.icons.some(([name]) => name === value))?.name ?? SCREEN_ICON_CATEGORIES[0].name
    ));
    const current = findScreenIcon(value);
    const CurrentIcon = current?.[2];
    const groups = query.trim()
        ? searchScreenIcons(query)
        : SCREEN_ICON_CATEGORIES.filter((item) => item.name === category);

    const panel = (
        <div className="screen-icon-picker" role="dialog" aria-label="选择图标">
            <input
                className="property-input"
                aria-label="搜索图标"
                placeholder="搜索图标名称"
                value={query}
                onChange={(event) => setQuery(event.target.value)}
            />
            {!query.trim() && (
                <nav className="screen-icon-picker__categories" aria-label="图标分类">
                    {SCREEN_ICON_CATEGORIES.map((item) => (
                        <button key={item.name} type="button" aria-pressed={item.name === category} onClick={() => setCategory(item.name)}>
                            {item.name}
                        </button>
                    ))}
                </nav>
            )}
            <div className="screen-icon-picker__grid">
                {groups.flatMap((group) => group.icons).map(([name, label, Icon]) => (
                    <button
                        key={name}
                        type="button"
                        title={`${label} · ${name}`}
                        aria-label={label}
                        aria-pressed={name === value}
                        onClick={() => {
                            onChange(name);
                            setOpen(false);
                        }}
                    >
                        <Icon size={20} strokeWidth={1.6} aria-hidden="true" />
                    </button>
                ))}
            </div>
            {groups.length === 0 && <small>没有匹配的图标</small>}
        </div>
    );

    return (
        <Popover open={open} onOpenChange={setOpen} trigger="click" placement="leftTop" content={panel} destroyTooltipOnHide>
            <button type="button" className="screen-icon-picker__trigger" aria-label="更换图标">
                {CurrentIcon ? <CurrentIcon size={16} strokeWidth={1.6} aria-hidden="true" /> : null}
                <span>{current ? `${current[1]} · ${current[0]}` : '选择图标'}</span>
            </button>
        </Popover>
    );
}
