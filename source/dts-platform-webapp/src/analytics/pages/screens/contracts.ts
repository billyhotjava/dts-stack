import type {
	CarouselConfig,
	ScreenComponent,
	ScreenCustomTheme,
	ScreenGlobalVariable,
	ScreenPage,
	ScreenScaleMode,
	ScreenTheme,
} from "./types";

export interface ScreenUpdateConflictComponentSnapshot {
	id: string;
	component: ScreenComponent;
}

export interface ScreenUpdateConflictMeta {
	mode: "component";
	baseUpdatedAt?: string | null;
	baseScreen: {
		name?: string | null;
		description?: string | null;
		width: number;
		height: number;
		backgroundColor?: string | null;
		backgroundImage?: string | null;
		fontFamily?: string | null;
		theme?: ScreenTheme | null;
		scaleMode?: ScreenScaleMode | null;
	};
	baseComponents: ScreenUpdateConflictComponentSnapshot[];
	baseVariables: ScreenGlobalVariable[];
	/** Sprint108: compared as whole values, so an older tab cannot silently put back pages or carousel. */
	basePages?: ScreenPage[];
	baseCarouselConfig?: CarouselConfig | null;
	baseV2Spec?: ScreenConfigExtension | null;
}

type ScreenConfigExtension = Record<string, unknown>;

export type ScreenWriteComponent = ScreenComponent;
export type ScreenWritePage = ScreenPage;

export interface ScreenWritePayload extends Record<string, unknown> {
	schemaVersion: number;
	name: string;
	description?: string;
	width: number;
	height: number;
	backgroundColor?: string;
	backgroundImage?: string;
	fontFamily?: string;
	theme?: ScreenTheme;
	customTheme?: ScreenCustomTheme;
	scaleMode?: ScreenScaleMode;
	components: ScreenWriteComponent[];
	globalVariables: ScreenGlobalVariable[];
	pages: ScreenWritePage[];
	carouselConfig?: CarouselConfig;
	v2Spec?: ScreenConfigExtension;
	migrationFrom?: string;
	// Sprint-24 F3：创建大屏强制必填，老版 update 路径仍可省略。
	classification?: "PUBLIC" | "INTERNAL" | "SECRET" | "CONFIDENTIAL";
	domainId?: string;
	_conflict?: ScreenUpdateConflictMeta;
	/** Sprint108 F1: POST /api/screens from a file keeps the file as the base of the next import. */
	importSource?: { fileName: string; packageText: string };
}
