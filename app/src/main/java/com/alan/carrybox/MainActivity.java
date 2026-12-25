package com.alan.carrybox;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.alan.carrybox.monitor.MonitorConfig;
import com.alan.carrybox.monitor.MonitorConfigStore;
import com.alan.carrybox.monitor.PushConfig;
import com.alan.carrybox.monitor.StorageSummary;
import com.alan.carrybox.monitor.TaskerAuthManager;
import com.alan.carrybox.monitor.TimeFormatters;
import com.alan.carrybox.monitor.UsagePushManager;
import com.alan.carrybox.monitor.UsageRepository;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private final ExecutorService statusExecutor = Executors.newSingleThreadExecutor();
    private TextView statusTextView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        View root = findViewById(R.id.main);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        statusTextView = findViewById(R.id.tv_home_status);

        Map<Integer, Class<? extends Activity>> routes = new LinkedHashMap<>();
        routes.put(R.id.btn_usage_monitor_settings, UsageMonitorSettingsActivity.class);
        routes.put(R.id.perm, AppPermissionSettingsActivity.class);
        routes.put(R.id.button_show, DynamicButtonActivity.class);

        for (Map.Entry<Integer, Class<? extends Activity>> entry : routes.entrySet()) {
            Button button = root.findViewById(entry.getKey());
            if (button != null) {
                final Class<? extends Activity> target = entry.getValue();
                button.setOnClickListener(v -> {
                    Intent intent = new Intent(getApplicationContext(), target);
                    startActivity(intent);
                });
            }
        }

        UsagePushManager.INSTANCE.ensureScheduledIfEnabled(getApplicationContext());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatusSummary();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        statusExecutor.shutdown();
    }

    private void refreshStatusSummary() {
        if (statusTextView == null || isFinishing() || isDestroyed() || statusExecutor.isShutdown()) return;
        statusExecutor.execute(() -> {
            MonitorConfig monitorConfig = MonitorConfigStore.INSTANCE.getMonitorConfig(getApplicationContext());
            PushConfig pushConfig = MonitorConfigStore.INSTANCE.getPushConfig(getApplicationContext());
            boolean taskerEnabled = TaskerAuthManager.INSTANCE.isTaskerQueryEnabled(getApplicationContext());
            StorageSummary summary = UsageRepository.getInstance(getApplicationContext()).getStorageSummary();

            StringBuilder sb = new StringBuilder();
            sb.append("前台记录开关：").append(monitorConfig.getMonitoringEnabled() ? "已开启" : "已停止").append("\n");
            sb.append("Tasker 本地查询：").append(taskerEnabled ? "已启用" : "已关闭").append("\n");
            sb.append("主动推送服务器：").append(pushConfig.getEnabled() ? "已开启" : "默认关闭").append("\n");
            sb.append("本地队列总计：").append(summary.getTotalRecords())
                    .append(" 条（Tasker 待同步 ").append(summary.getPendingTaskerCount())
                    .append(" / 推送待同步 ").append(summary.getPendingPushCount()).append("）\n");

            if (summary.getLatestSnapshot() != null) {
                sb.append("最近记录：")
                        .append(summary.getLatestSnapshot().getAppName())
                        .append(" (").append(summary.getLatestSnapshot().getPackageName()).append(")");
                if (!summary.getLatestSnapshot().getPageTitle().isEmpty()) {
                    sb.append(" - ").append(summary.getLatestSnapshot().getPageTitle());
                }
                sb.append("\n记录时间：")
                        .append(TimeFormatters.INSTANCE.toLocalDisplay(summary.getLatestSnapshot().getTimestampMs()));
            } else {
                sb.append("最近记录：暂无");
            }

            final String text = sb.toString();
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && statusTextView != null) {
                    statusTextView.setText(text);
                }
            });
        });
    }
}