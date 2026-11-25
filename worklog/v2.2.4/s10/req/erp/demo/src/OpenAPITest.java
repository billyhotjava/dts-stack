import nccloud.open.api.auto.token.cur.utils.APICurUtils;
import nccloud.open.api.auto.token.itf.IAPIUtils;

/** 用友 YonBIP/NCC OPM OpenAPI 协议参考。本机只使用合成凭据，正式联调通过托管连接运行。 */
public class OpenAPITest {
    public static void main(String[] args) throws Exception {
        String host = requiredEnvironment("ERP_HOST");
        String port = requiredEnvironment("ERP_PORT");
        String bizCenter = requiredEnvironment("ERP_BIZ_CENTER");
        String appId = requiredEnvironment("ERP_APP_ID");
        String appSecret = requiredEnvironment("ERP_APP_SECRET");
        String publicKey = requiredEnvironment("ERP_RSA_PUBLIC_KEY");

        IAPIUtils util = new APICurUtils();
        util.init(host, port, bizCenter, appId, appSecret, publicKey, null, null);
        String token = util.getToken();
        util.setApiUrl("nccloud/api/pim/bi/queryData");
        util.getAPIRetrun(token, "{}");
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少环境变量 " + name);
        }
        return value;
    }
}
