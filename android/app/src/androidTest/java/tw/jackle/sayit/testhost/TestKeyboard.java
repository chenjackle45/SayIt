package tw.jackle.sayit.testhost;

import android.graphics.Color;
import android.graphics.Region;
import android.inputmethodservice.InputMethodService;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 模擬別家鍵盤：上方可以冒出一顆不滿寬的提示泡泡，本體也可以變矮、變窄。
 * 泡泡算進可觸控範圍，跟 Google 鍵盤的「Drag here to replace」一樣（2026-12-23 模擬器量到）。
 * 用 Java 寫，因為這支跑在測試安裝檔自己的程序，那裡沒有 Kotlin 執行庫。
 */
public class TestKeyboard extends InputMethodService {
    public static final int KEYS = 240;
    private static final int BUBBLE = 46;
    private FrameLayout root;
    private View body;
    private View bubble;

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override public View onCreateInputView() {
        root = new FrameLayout(this);
        body = new View(this);
        body.setBackgroundColor(Color.LTGRAY);
        root.addView(body, new FrameLayout.LayoutParams(-1, dp(KEYS), Gravity.BOTTOM));
        bubble = new View(this);
        bubble.setBackgroundColor(Color.MAGENTA);
        root.addView(bubble, new FrameLayout.LayoutParams(dp(160), dp(BUBBLE), Gravity.TOP | Gravity.RIGHT));
        bubble.setVisibility(View.INVISIBLE);
        root.setMinimumHeight(dp(KEYS + BUBBLE));
        return root;
    }

    @Override public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override public void onComputeInsets(Insets out) {
        super.onComputeInsets(out);
        if (root == null || body.getHeight() == 0) return;
        int[] at = new int[2];
        body.getLocationInWindow(at);
        out.contentTopInsets = at[1];
        out.visibleTopInsets = at[1];
        out.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
        out.touchableRegion.set(at[0], at[1], at[0] + body.getWidth(), at[1] + body.getHeight());
        // 鍵盤自己畫導覽列的手機，系統會把底部滿寬的一條加進來（NavigationBarController.updateTouchableInsets）；模擬器不會，這裡照著加
        if (body.getWidth() < root.getWidth()) {
            int bottom = at[1] + body.getHeight();
            out.touchableRegion.op(0, bottom - dp(24), root.getWidth(), bottom, Region.Op.UNION);
        }
        if (bubble.getVisibility() == View.VISIBLE) {
            bubble.getLocationInWindow(at);
            out.touchableRegion.op(at[0], at[1], at[0] + bubble.getWidth(), at[1] + bubble.getHeight(), Region.Op.UNION);
        }
    }

    /** 測試從輸入框送過來的指令。 */
    @Override public void onAppPrivateCommand(String action, Bundle data) {
        if ("bubble".equals(action)) bubble.setVisibility(data.getBoolean("shown") ? View.VISIBLE : View.INVISIBLE);
        if ("keys".equals(action)) body.getLayoutParams().height = dp(data.getInt("height"));
        if ("narrow".equals(action)) body.getLayoutParams().width = dp(data.getInt("width"));
        root.requestLayout();
    }
}
