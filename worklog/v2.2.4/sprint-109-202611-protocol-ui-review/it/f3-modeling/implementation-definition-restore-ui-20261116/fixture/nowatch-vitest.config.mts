import original from "/opt/prod/s10/v2.2.4/source/dts-platform-webapp/vite.config";
export default async function(env) {
 const config = typeof original === "function" ? await original(env) : await original;
 return {...config,server:{...config.server,watch:null}};
}
