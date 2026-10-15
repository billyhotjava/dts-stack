import { m } from "motion/react";
import type { ReactNode } from "react";
import { Helmet } from "react-helmet-async";
import { useTranslation } from "react-i18next";
import { NavLink, useLocation } from "react-router";
import MotionContainer from "@/components/animate/motion-container";
import { varBounce } from "@/components/animate/variants/bounce";
import { GLOBAL_CONFIG } from "@/global-config";
import { useMenuStore } from "@/store/menuStore";
import { Button } from "@/ui/button";
import { Text, Title } from "@/ui/typography";
import { resolveErrorHomePath } from "@/utils/menuLanding";

interface ErrorLayoutProps {
	title: string;
	desc?: ReactNode;
	svg?: ReactNode;
	helmetTitle?: string;
	homePath?: string;
	buttonText?: string;
	slots?: {
		footer?: ReactNode;
	};
}

export default function ErrorLayout({
	title,
	desc,
	svg,
	helmetTitle,
	homePath,
	buttonText,
	slots = {},
}: ErrorLayoutProps) {
	const { t } = useTranslation();
	const { pathname } = useLocation();
	const menus = useMenuStore((state) => state.menus);
	const loaded = useMenuStore((state) => state.loaded);
	// A fixed default route sent ungranted accounts back to the same 403 page (S10DC-176).
	const homeTarget = homePath ?? resolveErrorHomePath(loaded ? menus : null, GLOBAL_CONFIG.defaultRoute, pathname);
	return (
		<>
			{helmetTitle && (
				<Helmet>
					<title>{helmetTitle}</title>
				</Helmet>
			)}
			<div className="m-auto max-w-[400px] flex items-center justify-center h-full">
				<MotionContainer className="flex flex-col items-center justify-center px-2 w-full gap-2">
					<m.div variants={varBounce().in}>
						<Title as="h2" className="text-center">
							{title}
						</Title>
					</m.div>
					{desc && (
						<m.div variants={varBounce().in}>
							<Text variant="subTitle1" color="secondary" align="center">
								{desc}
							</Text>
						</m.div>
					)}
					{svg && <m.div variants={varBounce().in}>{svg}</m.div>}

					{/* Slots: footer */}
					{slots.footer ? (
						slots.footer
					) : (
						<NavLink to={homeTarget} className="mt-4 w-full flex justify-center">
							<Button size="lg" variant="contrast">
								{buttonText || t("sys.errorPage.actions.goHome", { defaultValue: "返回首页" })}
							</Button>
						</NavLink>
					)}
				</MotionContainer>
			</div>
		</>
	);
}
