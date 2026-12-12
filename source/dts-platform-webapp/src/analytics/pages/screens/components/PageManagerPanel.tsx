import { Dropdown } from "antd";
import { useEffect, useRef, useState } from "react";

export interface PageManagerItem {
	id: string;
	name: string;
}

interface PageManagerPanelProps {
	pages: PageManagerItem[];
	currentPageIndex: number;
	onSwitchPage: (index: number) => void;
	onAddPage: () => void;
	onDeletePage: (index: number) => void;
	onDuplicatePage: (index: number) => void;
	onRenamePage: (index: number, name: string) => void;
	onMovePage: (fromIndex: number, toIndex: number) => void;
}

export function PageManagerPanel({
	pages,
	currentPageIndex,
	onSwitchPage,
	onAddPage,
	onDeletePage,
	onDuplicatePage,
	onRenamePage,
	onMovePage,
}: PageManagerPanelProps) {
	const [renamingIndex, setRenamingIndex] = useState<number | null>(null);
	const [renameValue, setRenameValue] = useState("");
	const renameInputRef = useRef<HTMLInputElement>(null);
	const activeTabRef = useRef<HTMLButtonElement>(null);
	const activePageId = pages[currentPageIndex]?.id;

	useEffect(() => {
		if (activePageId) activeTabRef.current?.scrollIntoView({ block: "nearest", inline: "nearest" });
	}, [activePageId]);

	useEffect(() => {
		if (renamingIndex !== null) {
			renameInputRef.current?.focus();
			renameInputRef.current?.select();
		}
	}, [renamingIndex]);

	function startRename(index: number) {
		setRenamingIndex(index);
		setRenameValue(pages[index].name);
	}

	function finishRename() {
		if (renamingIndex !== null && renameValue.trim()) {
			onRenamePage(renamingIndex, renameValue.trim());
		}
		setRenamingIndex(null);
	}

	return (
		<section aria-label="页面管理" className="designer-page-controls">
			<div className="designer-page-controls__tabs">
				{pages.map((page, index) => {
					const isActive = index === currentPageIndex;
					if (index === renamingIndex) {
						return (
							<input
								key={page.id}
								ref={renameInputRef}
								aria-label="页面名称"
								className="zoom-select h-7 w-28 shrink-0"
								value={renameValue}
								onChange={(event) => setRenameValue(event.target.value)}
								onBlur={finishRename}
								onKeyDown={(event) => {
									if (event.key === "Enter") finishRename();
									if (event.key === "Escape") setRenamingIndex(null);
								}}
							/>
						);
					}
					return (
						<Dropdown
							key={page.id}
							placement="topLeft"
							trigger={["contextMenu"]}
							menu={{
								items: [
									{ key: "rename", label: "重命名", onClick: () => startRename(index) },
									{ key: "duplicate", label: "复制页面", onClick: () => onDuplicatePage(index) },
									index > 0 ? { key: "previous", label: "前移", onClick: () => onMovePage(index, index - 1) } : null,
									index < pages.length - 1
										? { key: "next", label: "后移", onClick: () => onMovePage(index, index + 1) }
										: null,
									pages.length > 1
										? {
												key: "delete",
												label: "删除页面",
												danger: true,
												onClick: () => {
													if (window.confirm(`确认删除页面"${page.name}"？`)) onDeletePage(index);
												},
											}
										: null,
								],
							}}
						>
							<button
								ref={isActive ? activeTabRef : undefined}
								type="button"
								className={`component-library-scope-btn designer-page-controls__tab${isActive ? " active" : ""}`}
								aria-current={isActive ? "page" : undefined}
								title={page.name}
								onClick={() => onSwitchPage(index)}
								onDoubleClick={() => startRename(index)}
							>
								<span aria-hidden="true" className="text-[var(--color-text-tertiary)]">
									{index + 1}
								</span>
								<span className="truncate">{page.name}</span>
							</button>
						</Dropdown>
					);
				})}
			</div>
			<button
				type="button"
				className="component-library-scope-btn shrink-0"
				aria-label="添加页面"
				title="添加页面"
				onClick={onAddPage}
			>
				+
			</button>
			<span className="shrink-0 whitespace-nowrap text-[var(--color-text-secondary)]">{pages.length} 页</span>
		</section>
	);
}
