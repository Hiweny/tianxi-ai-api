import com.hiweny.tianxiapi.core.TianxiClient;
import com.hiweny.tianxiapi.server.ApiRouter;
import com.hiweny.tianxiapi.server.HttpServer;

public class JvmServerMain {
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18787;
        String model = args.length > 1 ? args[1] : TianxiClient.DEFAULT_MODEL;
        String key = args.length > 2 ? args[2] : "sk-tianxi";
        String imei = args.length > 3 ? args[3] : "860000000000001";
        TianxiClient client = new TianxiClient(imei, System.out::println);
        ApiRouter router = new ApiRouter(client, key, model, System.out::println);
        HttpServer server = new HttpServer(port, router, System.out::println);
        server.start();
        System.out.println("[jvm] http://127.0.0.1:" + port + "/v1  key=" + key);
        Thread.currentThread().join();
    }
}
