package app.pixelanimations;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(0xFF202124);
        view.setGravity(Gravity.START);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(36), dp(24), dp(24));
        root.setBackgroundColor(0xFFF7F7FB);

        root.addView(text("PixelAnimations", 30, true));
        TextView subtitle = text("Launcher animation engine", 15, false);
        subtitle.setPadding(0, dp(6), 0, dp(28));
        root.addView(subtitle);

        TextView status = text(
            "PROJECT STATUS\n\n" +
            "Configuration app: Ready\n" +
            "Module entry point: Registered\n" +
            "libxposed API: 102\n" +
            "Animation hooks: Not installed\n" +
            "System modifications: None", 16, false);
        status.setPadding(dp(18), dp(20), dp(18), dp(20));
        status.setBackgroundColor(0xFFFFFFFF);
        root.addView(status);

        TextView safety = text(
            "SAFETY FIRST\n\n" +
            "This initial build only verifies module recognition. " +
            "No launcher or Android framework methods are modified. " +
            "Animation features will be introduced individually after compatibility checks.",
            14, false);
        safety.setPadding(0, dp(28), 0, 0);
        root.addView(safety);
        setContentView(root);
    }
}
