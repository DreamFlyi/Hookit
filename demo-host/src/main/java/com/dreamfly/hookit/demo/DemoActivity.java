package com.dreamfly.hookit.demo;

import android.app.Activity;
import android.os.Bundle;
import android.widget.*;
import java.util.concurrent.Callable;

public final class DemoActivity extends Activity {
    public static volatile Callable<String> nativeHookProbe;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(40, 100, 40, 40);
        TextView title = new TextView(this);
        title.setText("Hookit 测试宿主 · v" + BuildConfig.REVISION);
        title.setTextSize(25);
        layout.addView(title);
        TextView help = new TextView(this);
        help.setText("在 Hookit 中扫描并发布后，重启此宿主，等待指纹验证，再点击测试。\n输入 throw 可观察原方法异常；关闭规则后应恢复原始问候语。");
        layout.addView(help);
        EditText input = new EditText(this);
        input.setSingleLine(true); input.setText("Hello"); layout.addView(input);
        TextView result = new TextView(this); result.setTextSize(20);
        Button test = new Button(this); test.setText("调用演示方法"); layout.addView(test);
        layout.addView(result);
        test.setOnClickListener(v -> {
            String value;
            try { value = DemoLogic.greeting(input.getText().toString()); }
            catch (Exception e) { value = "原方法抛出：" + e.getMessage(); }
            result.setText(value + "\n原方法调用次数：" + DemoLogic.originalCalls.get());
        });
        Button nativeTest = new Button(this);
        nativeTest.setText("运行 Native Hook 自检");
        layout.addView(nativeTest);
        TextView nativeResult = new TextView(this);
        layout.addView(nativeResult);
        nativeTest.setOnClickListener(v -> {
            Callable<String> probe = nativeHookProbe;
            if (probe == null) {
                nativeResult.setText("模块尚未连接。请在 LSPosed 中勾选演示宿主，重启宿主后再试。");
                return;
            }
            nativeTest.setEnabled(false);
            nativeResult.setText("正在验证 Native Hook…");
            new Thread(() -> {
                String message;
                try { message = probe.call(); }
                catch (Exception | LinkageError error) { message = "自检失败：" + error; }
                final String outcome = message;
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    nativeResult.setText(outcome);
                    nativeTest.setEnabled(true);
                });
            }, "Hookit-native-probe").start();
        });
        setContentView(layout);
    }
}
