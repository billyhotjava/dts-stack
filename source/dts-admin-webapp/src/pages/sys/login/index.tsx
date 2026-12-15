import { Star } from "lucide-react";
import { Navigate, useSearchParams } from "react-router";
import WindFarm from "@/assets/images/background/offshore-wind.svg";
import LocalePicker from "@/components/locale-picker";
import { GLOBAL_CONFIG } from "@/global-config";
import { useBilingualText } from "@/hooks/useBilingualText";
import SettingButton from "@/layouts/components/setting-button";
import { useUserToken } from "@/store/userStore";
import { Alert, AlertDescription, AlertTitle } from "@/ui/alert";
import LoginForm from "./login-form";
import { LoginProvider } from "./providers/login-provider";
import RegisterForm from "./register-form";
import ResetForm from "./reset-form";

function LoginPage() {
	const token = useUserToken();
	const [searchParams] = useSearchParams();
	const bilingual = useBilingualText();

	if (token.accessToken) {
		return <Navigate to="/admin" replace />;
	}

	const reason = searchParams.get("reason");
	let sessionMessage: string | null = null;
	switch (reason) {
		case "concurrent-login":
			sessionMessage = "检测到该账号已在其他浏览器登录，当前会话已退出，请重新登录。";
			break;
		case "session-expired":
			sessionMessage = "会话已过期，请重新登录以继续使用系统。";
			break;
		case "signed-out":
			sessionMessage = "您已退出登录，如需继续使用请重新登录。";
			break;
		default:
			sessionMessage = null;
	}

	const brandLabel = bilingual("sys.login.brandName");
	const brandIllustrationAlt = bilingual("sys.login.brandIllustrationAlt");
	const showClassifiedLoginBadge = GLOBAL_CONFIG.showClassifiedLoginBadge;

	return (
		<div className="relative grid min-h-screen lg:grid-cols-2 bg-background">
			<div className="relative hidden overflow-hidden bg-[#0a3554] lg:block">
				<img src={WindFarm} alt={brandIllustrationAlt} className="absolute inset-0 h-full w-full object-cover" />
				<div className="absolute left-[9%] right-[6%] top-[10%] text-white">
					<p className="mb-4 text-xs font-semibold tracking-[0.24em] text-cyan-100">OFFSHORE WIND</p>
					<p className="text-[clamp(24px,2.4vw,42px)] font-semibold tracking-wide">
						{bilingual("sys.login.windScenarios")}
					</p>
				</div>
			</div>
			<div className="flex min-w-0 flex-col gap-4 p-6 pt-16 md:p-10">
				{showClassifiedLoginBadge ? (
					<div className="flex justify-center gap-2 md:justify-start">
						<div className="flex items-center gap-3 font-medium cursor-default">
							<Star className="h-8 w-8 text-red-600" fill="currentColor" strokeWidth={1.5} />
							<span className="text-2xl font-semibold leading-tight text-foreground">{brandLabel}</span>
						</div>
					</div>
				) : null}
				<div className="flex flex-1 items-center justify-center">
					<div className="w-full max-w-[390px]">
						{sessionMessage ? (
							<Alert variant="destructive" className="mb-4">
								<AlertTitle>安全提醒</AlertTitle>
								<AlertDescription>{sessionMessage}</AlertDescription>
							</Alert>
						) : null}
						<LoginProvider>
							<LoginForm />
							<RegisterForm />
							<ResetForm />
						</LoginProvider>
					</div>
				</div>
			</div>

			<div className="absolute right-2 top-2 flex flex-row items-center gap-2">
				<LocalePicker />
				<SettingButton />
			</div>
		</div>
	);
}
export default LoginPage;
