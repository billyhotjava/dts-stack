import type { CSSProperties } from "react";
import keys from "./libraryPreviews.json";
import atlas from "./libraryPreviews.webp";

const slots = new Map(keys.map((key, index) => [key, index]));
const rows = Math.ceil(keys.length / 8);

export function libraryPreviewStyle(type: string, name: string): CSSProperties | undefined {
	const index = slots.get(type + ":" + name);
	if (index === undefined) return undefined;
	return {
		backgroundImage: `url("${atlas}")`,
		backgroundSize: `800% ${rows * 100}%`,
		backgroundPosition: `${(index % 8) / 7 * 100}% ${Math.floor(index / 8) / (rows - 1) * 100}%`,
	};
}
