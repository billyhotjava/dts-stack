import nccloud.open.api.auto.token.cur.utils.APICurUtils;
import nccloud.open.api.auto.token.itf.IAPIUtils;

public class OpenAPITest
{
    public static void main(String[] args) throws Exception {
        IAPIUtils util = null;
        // util = new APIOldUtils(); // 2021.05之前的版本
        util = new APICurUtils();//2021.05版本及以后版本
        // 服务地址ip
        String ip = "127.0.0.1";
// 服务地址端口号
        String port = "8080";
// 账套编码，开发环境使用develop，生产环境需要使用用root账号登录，在“系统管理”节点查看账套编码
        String busi_center = "S001";
// 第三方应用编码
        String app_id = "BI";
// app_secret，用于请求加签
        String app_secret = "f96fc1eda9f94c828d8e";
// 公钥，加解密使用
        String public_key = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAiRXfllBFcNBFbWTddarDUmA6JMnY9uk2hvq5S3fY7CbEi7n2En/nQX9rK2QKLhQ5YrrwRze+ECIXBiHdp/tIu+yhhQ+PyFXvYeeKFoQOyVvbrmQGyphSciO6XHTV9+JieAEbqGk3cM6zPBEVqGIXBbXm2X5O/eqlpF+WZxu4Zv/PdDp0M8th9li4r8NCR05axX/DdluubT7uxZHOGGFR/A210RdI6K6TII3XISwdVz7oaoUgLaECMj2wVPz3iGamSeCI1oFkFLz00pBMiafXbRnlwHwOurT/WmQ8NXMxsZac06km2ZqLA/7QahWSPn7kEWArj00un49l/wo78JK5owIDAQAB";
// ncc用户名
        String ncc_user = "15884605550";
// ncc用户密码
        String password = "";

        util.init(ip, port, busi_center, app_id, app_secret, public_key, ncc_user, null);

        String token = util.getToken();

        // 请求的OpenAPI接口地址，注意nccloud前面没有"/"
        String apiuri = "nccloud/api/pim/bi/queryData";
        util.setApiUrl(apiuri);
// 对应接口地址的请求参数
        String requestParam = "{}";
// 携带token访问接口，获取结果
        String result = util.getAPIRetrun(token, requestParam);
        System.out.println(result);

    }
}
