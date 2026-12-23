package tw.example

// android-emulator-result.test.ts 用的樣本，不會被編譯。
// 前三種寫法照 android/app/src/androidTest 裡實際出現的樣子寫；後兩種現在沒有人用，但 JUnit 允許。

class SampleTest {
    @Test fun sameLine() {
    }

    @Test
    fun nextLine() {
    }

    @Test
    @SdkSuppress(minSdkVersion = 30)
    fun afterAnotherAnnotation() {
    }

    @Test(expected = IllegalStateException::class)
    fun withArguments() {
    }

    @Test // 標註後面接註解
    fun afterComment() {
    }

    // 名字用反引號包起來的取不到。真的跑到這一條時，判讀會說「跑到了原始碼裡沒有的」
    @Test
    fun `name with spaces`() {
    }

    private fun notATest() {
    }
}
