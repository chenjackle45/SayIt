package tw.jackle.sayit.ui

import org.junit.Assert.assertFalse
import org.junit.Test

class FloatingSuggestionTest {
    /** 單元測試環境的 Android 版本是 0，代表 Android 12 以下：浮動麥克風不能用，就不推薦 */
    @Test fun notSuggestedBelowAndroid13() {
        assertFalse(AppUiState(floatingEnabled = false, floatingIntroSeen = false).shouldSuggestFloating)
    }
}
