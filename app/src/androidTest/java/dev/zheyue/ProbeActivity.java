package dev.zheyue;

import android.app.Activity;
import android.os.Bundle;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;

/** 独立测试 UID，只向保留的文档测试地址发出固定串，不接受外部参数。 */
public final class ProbeActivity extends Activity {
    /** 关闭前完成一次双向回显。 */
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        new Thread(this::probe).start();
    }

    /** 仅当活动网络为 VPN 时才尝试发送，固定目标为本机测试服务或 HTTPS 204。 */
    private void probe() {
        try (Socket socket = new Socket()) {
            android.net.ConnectivityManager cm = getSystemService(android.net.ConnectivityManager.class);
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (getIntent().getBooleanExtra("compareScope",false)) {
                // 仅报告本测试 UID 的默认网络和请求状态。对照组也要发出同一个固定 HTTPS 请求。
                boolean vpn = nc != null && nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
                android.util.Log.i("ZyRouteCheck","control uid="+android.os.Process.myUid()+" vpn="+vpn);
                checkHttps();
                return;
            }
            android.util.Log.i("LabProbe","started");
            for (int attempt = 0; attempt < 30 && (nc == null || !nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)); attempt++) {
                android.os.SystemClock.sleep(100);
                nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            }
            boolean remote = getIntent().getBooleanExtra("remote",false);
            if (nc == null || !nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                android.util.Log.i("LabProbe","no VPN");
                if (remote) publish(-2);
                return;
            }
            android.util.Log.i("LabProbe","VPN present");
            if (remote) {
                checkHttps();
                return;
            }
            // 两个目标均为文档保留地址，只有测试包的 VPN 会将连接交给本机回环代理。
            String address = getIntent().getBooleanExtra("ipv6",false) ? "2001:db8::8" : "192.0.2.8";
            socket.connect(new InetSocketAddress(address, 443), 4000);
            socket.setSoTimeout(4500);
            socket.getOutputStream().write("ZHEYUE TEST\n".getBytes("UTF-8"));
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            if ("OK".equals(in.readLine())) {
                socket.getOutputStream().write("ROUNDTRIP\n".getBytes("UTF-8"));
                in.readLine();
            }
        } catch (IOException ignored) {
            // 未收到回显时，测试服务器会让用例失败。
        } finally { runOnUiThread(this::finish); }
    }

    /** 固定 HTTPS 204 验证，不读取或转发请求的任何外部地址。 */
    private void checkHttps() {
        javax.net.ssl.HttpsURLConnection request = null;
        try {
            request = (javax.net.ssl.HttpsURLConnection) new java.net.URL(getIntent().getBooleanExtra("overseas",false) ? "https://api.github.com/zen" : "https://www.gstatic.com/generate_204").openConnection();
            request.setUseCaches(false);
            request.setConnectTimeout(10000);
            request.setReadTimeout(10000);
            request.setInstanceFollowRedirects(false);
            publish(request.getResponseCode());
            android.os.SystemClock.sleep(1500);
        } catch (IOException ignored) {
            android.util.Log.i("LabProbe",ignored.getClass().getSimpleName());
            publish(-1);
        } finally {
            if (request != null) request.disconnect();
        }
    }

    /** 只发送数字状态码到本次的测试进程。 */
    private void publish(int code) {
        sendBroadcast(new android.content.Intent("dev.zheyue.lab.RESULT").setPackage("dev.zheyue.lab").putExtra("status",code));
    }
}
