package com.gathin.tvhome.uploader;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Locale;

/**
 * The TV side of the phone page: the address to type, what has arrived, and what the server is doing.
 *
 * <p>The screen is the only UI. It says the LAN address in type large enough to read from a sofa, because that
 * address is the whole setup step - no account, no pairing code, no cloud.
 */
public class UploadActivity extends Activity implements PhoneServer.Sink {

    private static final int ASK_STORAGE = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private PhoneServer server;
    private TextView address;
    private TextView state;
    private TextView list;
    private LinearLayout root;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, ASK_STORAGE);
            return;
        }
        startServing();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != ASK_STORAGE) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startServing();
        } else {
            state.setText("没有存储权限，传不了片。请在系统设置里允许本应用读写存储。");
        }
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(48), dp(40), dp(48), dp(32));
        root.setBackgroundColor(Color.parseColor("#0F1A24"));

        TextView title = text(getString(R.string.title), 34, "#FFFFFF");
        root.addView(title);
        root.addView(text(getString(R.string.hint_connect), 20, "#93A4B5"));

        address = text("……", 46, "#4FA3E8");
        address.setPadding(0, dp(18), 0, dp(6));
        root.addView(address);

        state = text(getString(R.string.state_idle), 18, "#93A4B5");
        root.addView(state);

        root.addView(text(getString(R.string.hint_drop), 19, "#C7D4E0"));

        list = text("", 17, "#8FA3B8");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = dp(18);
        root.addView(scroll, lp);

        setContentView(root);
    }

    private void startServing() {
        File dir = PhoneServer.uploadDir();
        if (!dir.exists() && !dir.mkdirs()) {
            state.setText("建不了目录 " + dir.getAbsolutePath() + "，检查存储权限。");
            return;
        }
        try {
            server = new PhoneServer(dir, this);
            int port = server.start();
            String ip = PhoneServer.localIp();
            address.setText("http://" + (ip == null ? "电视IP" : ip) + ":" + port);
            state.setText(getString(R.string.state_serving) + " · 保存到 " + dir.getAbsolutePath());
            refreshList();
        } catch (Exception e) {
            state.setText("端口 8790-8799 都被占用，服务起不来：" + e.getMessage());
        }
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---- PhoneServer.Sink: called from the server thread ----

    @Override
    public void onSaved(File file) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                refreshList();
                Toast.makeText(UploadActivity.this, "收到 " + file.getName(), Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onLog(String line) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                state.setText(line);
            }
        });
    }

    private void refreshList() {
        File dir = PhoneServer.uploadDir();
        File[] files = dir.listFiles();
        StringBuilder sb = new StringBuilder("电视上已有的片子：\n\n");
        int count = 0;
        if (files != null) {
            for (File f : files) {
                if (!f.isFile() || f.length() == 0) continue;
                count++;
                sb.append(String.format(Locale.ROOT, "· %s    %.1f MB\n", f.getName(), f.length() / 1048576f));
            }
        }
        if (count == 0) sb.append("还没有。用手机传一个吧。");
        list.setText(sb.toString());
    }

    private TextView text(String s, int sp, String color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(Color.parseColor(color));
        v.setGravity(Gravity.START);
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
